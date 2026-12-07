/**
 * A monitoring strategy (StrategyController): a type, the pairs it watches, its parameters and whether
 * it is on. The strategy monitor records runtime evaluations separately from trigger statistics.
 */
import { normalizeSymbol } from '@/domains/market/model'
import { countIn, isRecord, momentIn, numberIn, textIn, type Fields } from '@/shared/lib/fields'

export interface Strategy {
  id: number
  name: string
  type: string
  /** Every collected pair (`*`), or the pairs listed. */
  symbols: 'all' | readonly string[]
  parameters: Readonly<Record<string, unknown>>
  enabled: boolean
  triggerCount: number | undefined
  lastTriggerAt: number | undefined
  description: string | undefined
  /**
   * What the backend's check finds wrong with the stored parameters; none when they pass. The engine skips a
   * strategy with problems even when it is on. Undefined when the backend does not say.
   */
  parameterProblems: readonly StrategyProblem[] | undefined
  evaluation: StrategyEvaluation | undefined
}

interface StrategyEvaluation {
  status: 'EVALUATED' | 'PARTIALLY_EVALUATED' | 'NOT_EVALUATED'
  observedAt: number
  validUntil: number
  targetCount: number
  evaluatedTargetCount: number
  reasons: ReadonlyMap<string, number>
}

/** Unusable runtime data leaves the configuration readable. */
function evaluationOf(raw: unknown, readAt: number): StrategyEvaluation | undefined {
  if (!isRecord(raw) || !isRecord(raw['reasons'])) return undefined
  if (typeof raw['observedAt'] !== 'string' || typeof raw['validUntil'] !== 'string') return undefined
  const observedAt = momentIn(raw, 'observedAt')
  const validUntil = momentIn(raw, 'validUntil')
  if (observedAt === undefined || validUntil === undefined || observedAt > readAt || validUntil <= readAt) {
    return undefined
  }
  const targetCount = countIn(raw, 'targetCount')
  const evaluatedTargetCount = countIn(raw, 'evaluatedTargetCount')
  if (targetCount === undefined || evaluatedTargetCount === undefined || evaluatedTargetCount > targetCount) {
    return undefined
  }
  const status =
    evaluatedTargetCount === 0
      ? 'NOT_EVALUATED'
      : evaluatedTargetCount === targetCount
        ? 'EVALUATED'
        : 'PARTIALLY_EVALUATED'
  if (raw['status'] !== status) return undefined
  const reasons = new Map<string, number>()
  for (const reason of Object.keys(raw['reasons']).toSorted()) {
    const count = countIn(raw['reasons'], reason)
    if (count === undefined || count === 0) return undefined
    reasons.set(reason, count)
  }
  return { status, observedAt, validUntil, targetCount, evaluatedTargetCount, reasons }
}

/** Parameters that are neither an object nor JSON text of one: the whole list is unreadable. */
export class MalformedParameters extends TypeError {
  constructor() {
    super('策略参数响应格式无效')
    this.name = 'MalformedParameters'
  }
}

/** `parameters`: an object, or JSON text of one; null or absent is none. Anything else breaks the response. */
function parametersOf(value: unknown): Readonly<Record<string, unknown>> {
  if (value === null || value === undefined) return {}
  if (isRecord(value)) return value
  if (typeof value === 'string') {
    try {
      const parsed: unknown = JSON.parse(value)
      if (isRecord(parsed)) return parsed
    } catch {
      // Falls through to the refusal below: text that is not a JSON object.
    }
  }
  throw new MalformedParameters()
}

/** `*` is every pair; otherwise the comma-separated pairs, normalized, each once. */
export function symbolsOf(text: string | undefined): Strategy['symbols'] {
  if (text === undefined || text.trim() === '*') return 'all'
  const pairs = text.split(',').flatMap((part) => {
    const symbol = normalizeSymbol(part)
    return symbol === undefined ? [] : [symbol]
  })
  return pairs.length === 0 ? 'all' : [...new Set(pairs)]
}

/** Only true, 1 and '1' are on (the baseline's rule). */
const enabledOf = (value: unknown): boolean => value === true || value === 1 || value === '1'

/** One strategy as the backend writes it (`StrategyConfigView`); a row without an id is not one. */
function strategyFrom(fields: Fields, readAt?: number): Strategy | undefined {
  const id = numberIn(fields, 'id')
  if (id === undefined || !Number.isSafeInteger(id)) return undefined
  const enabled = enabledOf(fields['enabled'])
  return {
    id,
    name: textIn(fields, 'strategyName') ?? `策略 ${String(id)}`,
    type: textIn(fields, 'strategyType') ?? '未知类型',
    symbols: symbolsOf(textIn(fields, 'symbols')),
    parameters: parametersOf(fields['parameters']),
    enabled,
    triggerCount: countIn(fields, 'triggerCount'),
    lastTriggerAt: momentIn(fields, 'lastTriggerTime'),
    description: textIn(fields, 'description'),
    parameterProblems: Array.isArray(fields['parameterProblems'])
      ? fields['parameterProblems'].map(problemOf)
      : undefined,
    evaluation: enabled && readAt !== undefined ? evaluationOf(fields['evaluation'], readAt) : undefined,
  }
}

/** `GET /strategies`: a list, or a page of one (`records`) when paging is asked for. */
export function strategiesFrom(data: unknown): Strategy[] {
  const rows = Array.isArray(data)
    ? data
    : isRecord(data) && Array.isArray(data['records'])
      ? data['records']
      : undefined
  if (rows === undefined) throw new TypeError('The strategy list is not a list.')
  const readAt = Date.now()
  return rows.flatMap((row: unknown) => (isRecord(row) ? (strategyFrom(row, readAt) ?? []) : []))
}

/** One strategy, answering a create or an update. */
export function savedStrategyOf(data: unknown): Strategy {
  const strategy = isRecord(data) ? strategyFrom(data) : undefined
  if (strategy === undefined) throw new TypeError('The saved strategy has no id.')
  return strategy
}

/** How many strategies there are, on, and of each type, counted from the list. */
export function statisticsOf(strategies: readonly Strategy[]): {
  total: number
  enabled: number
  byType: ReadonlyMap<string, number>
} {
  const byType = new Map<string, number>()
  for (const strategy of strategies) byType.set(strategy.type, (byType.get(strategy.type) ?? 0) + 1)
  return { total: strategies.length, enabled: strategies.filter((each) => each.enabled).length, byType }
}

/** One thing the backend's check found wrong: the field (`parameters.<key>` for a parameter), a code, and why. */
export interface StrategyProblem {
  field: string
  code: string
  message: string
}

function problemOf(raw: unknown): StrategyProblem {
  const field = isRecord(raw) ? textIn(raw, 'field') : undefined
  const code = isRecord(raw) ? textIn(raw, 'code') : undefined
  const message = isRecord(raw) ? textIn(raw, 'message') : undefined
  if (field === undefined || code === undefined || message === undefined)
    throw new TypeError('A validation problem lacks its field, code or message.')
  return { field, code, message }
}

/** The backend's check of a strategy: the problems it found, none when it is valid. */
export function problemsOf(data: unknown): readonly StrategyProblem[] {
  if (!isRecord(data) || typeof data['valid'] !== 'boolean' || !Array.isArray(data['errors']))
    throw new TypeError('The validation answered without valid and errors.')
  const problems = data['errors'].map(problemOf)
  if (data['valid'] !== (problems.length === 0)) throw new TypeError('The validation contradicts its own problems.')
  return problems
}

/** The backend found the strategy invalid before saving it, and said why. */
export class StrategyRefused extends Error {
  readonly problems: readonly StrategyProblem[]

  constructor(problems: readonly StrategyProblem[]) {
    super('The backend found the strategy invalid.')
    this.name = 'StrategyRefused'
    this.problems = problems
  }
}
