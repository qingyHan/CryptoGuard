/**
 * The investigation's answer (sidecar `AgentResponse`), from the stream's `final` event or from the
 * JSON reply. Every known field must have its type when present; null means absent; a field of the wrong
 * type fails the read rather than being guessed at. Unknown fields are ignored.
 */
import type { AgentReply, AgentStep, AnswerView } from '../model/reply'

type Fields = Readonly<Record<string, unknown>>

const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

function present<T>(fields: Fields, key: string, check: (value: unknown) => value is T, what: string): T | undefined {
  const value = fields[key]
  if (value === undefined || value === null) return undefined
  if (!check(value)) throw new TypeError(`The answer's ${key} is not ${what}.`)
  return value
}

const isString = (value: unknown): value is string => typeof value === 'string'
const isBoolean = (value: unknown): value is boolean => typeof value === 'boolean'
const isFinite = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value)
const isCount = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0

const text = (fields: Fields, key: string): string | undefined => present(fields, key, isString, 'text')

/** A tool's input or output as text: kept as it is when it is text, written out as JSON otherwise. */
function asText(value: unknown): string | undefined {
  if (value === undefined || value === null) return undefined
  return typeof value === 'string' ? value : JSON.stringify(value)
}

function stepOf(row: unknown, index: number): AgentStep {
  if (!isRecord(row)) throw new TypeError("The answer's steps are not all objects.")
  const position = present(row, 'stepIndex', isFinite, 'a number')
  return {
    position: index,
    number: position === undefined ? index + 1 : position + 1,
    action: text(row, 'actionName'),
    thought: text(row, 'thought'),
    durationMs: present(row, 'latencyMs', isFinite, 'a number'),
    input: asText(row['actionInput']),
    observation: asText(row['observation']),
  }
}

/** The answer's view: an object, or JSON text of one; `{}` or one without a type is no view. */
function viewOf(value: unknown): AnswerView | undefined {
  if (value === undefined || value === null) return undefined
  let spec: unknown = value
  if (typeof value === 'string') {
    try {
      spec = JSON.parse(value)
    } catch {
      throw new TypeError("The answer's viewSpec is not JSON.")
    }
  }
  if (!isRecord(spec)) throw new TypeError("The answer's viewSpec is not an object.")
  const type = spec['type']
  if (typeof type !== 'string' || type.trim() === '') return undefined
  const title = spec['title']
  return {
    type: type.trim(),
    title: typeof title === 'string' && title.trim() !== '' ? title.trim() : undefined,
    data: spec['data'] ?? spec,
  }
}

function instantOf(value: string | undefined): number | undefined {
  if (value === undefined) return undefined
  const parsed = Date.parse(value)
  return Number.isNaN(parsed) ? undefined : parsed
}

/**
 * The answer in `data`. `streamedAnswer` is the text the stream's `delta` events carried: the `final`
 * event leaves the answer out when it already went that way.
 */
export function agentReplyOf(data: unknown, streamedAnswer?: string): AgentReply {
  if (!isRecord(data)) throw new TypeError('The answer is not an object.')
  const steps = present(data, 'steps', Array.isArray, 'a list') ?? []
  const answer = text(data, 'answer') ?? text(data, 'content') ?? streamedAnswer
  if (answer === undefined) throw new TypeError('The answer has no text.')
  // Typed even when not shown, so a malformed answer is refused as a whole.
  for (const key of ['mode', 'fallbackReason', 'dataMissingReason', 'correlationId', 'messageId', 'createdAt'])
    text(data, key)
  for (const key of ['tokensIn', 'tokensOut', 'totalTokens', 'totalLatencyMs']) present(data, key, isFinite, 'a number')
  return {
    answer,
    sessionId: text(data, 'sessionId'),
    correlationId: text(data, 'correlationId'),
    messageId: text(data, 'messageId'),
    createdAt: instantOf(text(data, 'createdAt')),
    grounded: present(data, 'grounded', isBoolean, 'true or false'),
    evidenceCount: present(data, 'evidenceCount', isCount, 'a count'),
    templateFallback: present(data, 'isTemplateFallback', isBoolean, 'true or false'),
    fallbackReason: text(data, 'fallbackReason'),
    dataMissingReason: text(data, 'dataMissingReason'),
    truncated: present(data, 'truncated', isBoolean, 'true or false') ?? false,
    steps: steps.map(stepOf),
    view: viewOf(data['viewSpec']),
  }
}
