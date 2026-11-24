/**
 * The investigation's answer (sidecar `AgentResponse`), from the stream's `final` event or from the
 * JSON reply. Every known field must have its type when present; null means absent; a field of the wrong
 * type fails the read rather than being guessed at. Unknown fields are ignored.
 */
import type { ResponseOrigin } from '@/shared/lib/http'

import type { AgentReply, AgentStep, AnswerView } from '../model/reply'
import type { ChatSession, Replay, RuleTrial, StoredMessage } from '../model/session'
import { replayFrom, utcMomentOf } from '../model/views'
import {
  caseOutcomeOf,
  caseSimilarityOf,
  type EvidenceNode,
  type Provenance,
  type WhyAnalogy,
  type WhyClaim,
  type WhyReport,
} from '../model/why'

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

const PROVENANCES: readonly Provenance[] = ['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN']

const provenanceOf = (value: unknown): Provenance => {
  const upper = typeof value === 'string' ? value.trim().toUpperCase() : ''
  return PROVENANCES.find((provenance) => provenance === upper) ?? 'UNKNOWN'
}

/** A field by its JSON name or the backend's alias (`counter_evidence` / `counterEvidence`). */
const aliased = (fields: Fields, snake: string, camel: string): unknown => fields[snake] ?? fields[camel]

/** A node's payload: the backend sends JSON text; an object is taken as it is. */
function payloadOf(value: unknown): { payload: unknown; readable: boolean } {
  if (typeof value !== 'string') return { payload: value, readable: value !== undefined && value !== null }
  try {
    return { payload: JSON.parse(value), readable: true }
  } catch {
    return { payload: undefined, readable: false }
  }
}

function nodeOf(value: unknown): EvidenceNode[] {
  if (!isRecord(value)) return []
  const nodeId = value['nodeId']
  if (typeof nodeId !== 'string' || nodeId === '') return []
  const relevance = value['relevanceScore']
  return [
    {
      nodeId,
      nodeType: typeof value['nodeType'] === 'string' ? value['nodeType'] : 'UNKNOWN',
      ...payloadOf(value['payload']),
      relevance: typeof relevance === 'number' && Number.isFinite(relevance) ? relevance : undefined,
      provenance: provenanceOf(value['provenance']),
    },
  ]
}

function claimsOf(value: unknown, what: string): WhyClaim[] {
  if (value === undefined || value === null) return []
  if (!Array.isArray(value)) throw new TypeError(`The ${what} of the report are not a list.`)
  return value.map((item: unknown) => {
    if (!isRecord(item) || typeof item['claim'] !== 'string') throw new TypeError(`An entry of ${what} has no claim.`)
    const ids = aliased(item, 'evidence_ids', 'evidenceIds')
    const confidence = item['confidence']
    return {
      claim: item['claim'],
      evidenceIds: Array.isArray(ids) ? ids.filter((id): id is string => typeof id === 'string') : [],
      confidence: typeof confidence === 'number' && Number.isFinite(confidence) ? confidence : undefined,
    }
  })
}

function analogiesOf(value: unknown): WhyAnalogy[] {
  if (value === undefined || value === null) return []
  if (!Array.isArray(value)) throw new TypeError('The analogies of the report are not a list.')
  return value.map((item: unknown) => {
    if (!isRecord(item) || typeof item['similarity'] !== 'number') {
      throw new TypeError('An analogy has no numeric similarity.')
    }
    const caseId = aliased(item, 'case_id', 'caseId')
    return {
      caseId: typeof caseId === 'string' && caseId !== '' ? caseId : '案例编号未提供',
      similarity: caseSimilarityOf(item),
      outcome: caseOutcomeOf(item),
    }
  })
}

/**
 * GET /cognition/why/{alertId}. The summary must be text and the reasons, counter-reasons and analogies
 * lists of their kind, or the report is not one. Who wrote it, and why a fallback did, is on the
 * envelope (FR-37; the `execution_path` / `degraded_reason` copies in data are deprecated and not read).
 * Measurements the deterministic fallback reports as 0 without measuring are left out.
 */
export function whyReportOf(data: unknown, origin: ResponseOrigin): WhyReport {
  if (!isRecord(data) || typeof data['summary'] !== 'string') throw new TypeError('The Why report has no summary.')
  const executionPath = origin.source
  const measured = executionPath === 'SIDECAR'
  const measure = (snake: string, camel: string): number | undefined => {
    const value = aliased(data, snake, camel)
    return measured && typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : undefined
  }
  const named = (snake: string, camel: string): string | undefined => {
    const value = aliased(data, snake, camel)
    return typeof value === 'string' && value !== '' ? value : undefined
  }
  const collection = aliased(data, 'collection_status', 'collectionStatus')
  const nodes: unknown[] = Array.isArray(data['nodes']) ? data['nodes'] : []
  return {
    summary: data['summary'],
    drivers: claimsOf(data['drivers'], 'drivers'),
    counterEvidence: claimsOf(aliased(data, 'counter_evidence', 'counterEvidence'), 'counter-evidence'),
    analogies: analogiesOf(data['analogies']),
    nodes: nodes.flatMap(nodeOf),
    collection: isRecord(collection)
      ? Object.fromEntries(
          Object.entries(collection).filter((entry): entry is [string, string] => typeof entry[1] === 'string'),
        )
      : {},
    model: named('model', 'model'),
    executionPath,
    degradedReason: origin.fallbackReason,
    latencyMs: measure('latency_ms', 'latencyMs'),
    tokensIn: measure('tokens_in', 'tokensIn'),
    tokensOut: measure('tokens_out', 'tokensOut'),
    correlationId: named('correlation_id', 'correlationId'),
  }
}

function sessionOf(row: unknown): ChatSession {
  if (!isRecord(row)) throw new TypeError('A saved conversation is not an object.')
  const sessionId = row['sessionId']
  if (typeof sessionId !== 'string' || sessionId.trim() === '') throw new TypeError('A saved conversation has no id.')
  const title = text(row, 'title')
  const symbol = text(row, 'symbol')
  return {
    sessionId,
    title: title?.trim() === '' ? undefined : title,
    symbol: symbol?.trim() === '' ? undefined : symbol,
    messageCount: present(row, 'messageCount', isCount, 'a count'),
    updatedAt: utcMomentOf(row['updatedAt']) ?? utcMomentOf(row['createdAt']),
  }
}

/** GET /cognition/chat/sessions: a list; no data is no conversations. */
export function chatSessionsOf(data: unknown): ChatSession[] {
  if (data === null || data === undefined) return []
  if (!Array.isArray(data)) throw new TypeError('The saved conversations are not a list.')
  return data.map(sessionOf)
}

function storedMessageOf(row: unknown): StoredMessage {
  if (!isRecord(row)) throw new TypeError('A saved message is not an object.')
  const role = text(row, 'role')
  if (role === 'assistant' || role === 'agent') return { role: 'agent', reply: agentReplyOf(row) }
  const content = text(row, 'content')
  if (content === undefined) throw new TypeError('A saved message has no text.')
  const message = { messageId: text(row, 'messageId'), text: content, at: instantOf(text(row, 'createdAt')) }
  return role === 'user' ? { role: 'user', ...message } : { role: 'system', ...message }
}

/** GET /cognition/chat/sessions/{id}/messages: oldest first, as the server keeps them. */
export function storedMessagesOf(data: unknown): StoredMessage[] {
  if (!Array.isArray(data)) throw new TypeError('The saved messages are not a list.')
  return data.map(storedMessageOf)
}

/** DELETE /cognition/chat/sessions/{id}: whether the server says it deleted that conversation. */
export function deletionOf(data: unknown): { deleted: boolean; sessionId: string } {
  if (!isRecord(data) || typeof data['deleted'] !== 'boolean' || typeof data['sessionId'] !== 'string') {
    throw new TypeError('The deletion answer is not { deleted, sessionId }.')
  }
  return { deleted: data['deleted'], sessionId: data['sessionId'] }
}

/** POST /cognition/cep/compile: the compiled rule, JSON text. */
export function compiledRuleOf(data: unknown): string {
  if (typeof data !== 'string' || data.trim() === '') throw new TypeError('The compiled rule is not text.')
  return data
}

const numberOf = (fields: Fields, key: string): number | undefined => present(fields, key, isFinite, 'a number')

/** POST /cognition/cep/dryrun. Its status and the moments it fired at are required. */
export function ruleTrialOf(data: unknown): RuleTrial {
  if (!isRecord(data) || typeof data['status'] !== 'string') throw new TypeError('The rule trial has no status.')
  const matched = data['matchedTimes']
  if (!Array.isArray(matched) || !matched.every(isString)) throw new TypeError('The rule trial has no list of moments.')
  const limitations = data['limitations']
  if (
    limitations !== undefined &&
    limitations !== null &&
    (!Array.isArray(limitations) || !limitations.every(isString))
  ) {
    throw new TypeError('The rule trial has invalid limitations.')
  }
  const unknown = data['unknownReasons']
  if (unknown !== undefined && unknown !== null && !isRecord(unknown)) {
    throw new TypeError('The rule trial has invalid unknown observation counts.')
  }
  const unknownReasons = Object.entries(unknown ?? {}).map(([reason, count]) => {
    if (!isCount(count)) throw new TypeError('The rule trial has an invalid unknown observation count.')
    return { reason, count }
  })
  const matchedAt = matched.map((moment) => {
    const at = utcMomentOf(moment)
    if (at === undefined) throw new TypeError('The rule trial has an invalid match moment.')
    return at
  })
  return {
    status: data['status'],
    engine: text(data, 'engine'),
    sampleBars: present(data, 'sampleBars', isCount, 'a count'),
    unknownBars: present(data, 'unknownBars', isCount, 'a count'),
    unknownReasons,
    observedDays: numberOf(data, 'observedDays'),
    totalTriggers: present(data, 'totalTriggers', isCount, 'a count'),
    perDay: numberOf(data, 'triggerFrequencyPerDay'),
    matchedAt,
    diagnostics: text(data, 'diagnostics'),
    limitations: limitations ?? [],
  }
}

/** POST /cognition/sandbox/replay (see `replayFrom`). */
export const replayOf = (data: unknown): Replay => replayFrom(data)
