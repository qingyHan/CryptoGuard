/**
 * A strategy being created or edited, as text where the person types. It is checked here against
 * what the backend checks (a name of at most 100 characters, a type, pairs, some parameter, a
 * description of at most 500) and against the parameter ranges the backend does not check.
 */
import { defaultsOf, parameterProblem, typeOf } from './registry'
import type { Strategy } from './strategy'

export interface StrategyDraft {
  id: number | undefined
  name: string
  type: string
  /** Every collected pair, or the pairs chosen. */
  allSymbols: boolean
  symbols: readonly string[]
  /** By parameter key, as typed; for a type that is not editable, the stored values as they are. */
  parameters: Readonly<Record<string, string>>
  /** Parameters typed for other types this session: switching back restores them. */
  typed: Readonly<Record<string, Readonly<Record<string, string>>>>
  description: string
  enabled: boolean
}

const NAME_MAX = 100
export const DESCRIPTION_MAX = 500

const textsOf = (values: Readonly<Record<string, number>>): Record<string, string> =>
  Object.fromEntries(Object.entries(values).map(([key, value]) => [key, String(value)]))

/** A new strategy of `type`, on by default, with the type's default parameters. */
export function newDraft(type: string): StrategyDraft {
  return {
    id: undefined,
    name: '',
    type,
    allSymbols: false,
    symbols: [],
    parameters: textsOf(defaultsOf(typeOf(type))),
    typed: {},
    description: '',
    enabled: true,
  }
}

/** The draft of a stored strategy; a parameter it lacks starts at the type's default. */
export function draftOf(strategy: Strategy): StrategyDraft {
  const type = typeOf(strategy.type)
  const stored = Object.fromEntries(
    Object.entries(strategy.parameters).map(([key, value]) => [
      key,
      typeof value === 'number' || typeof value === 'string' ? String(value) : JSON.stringify(value),
    ]),
  )
  return {
    id: strategy.id,
    name: strategy.name,
    type: strategy.type,
    allSymbols: strategy.symbols === 'all',
    symbols: strategy.symbols === 'all' ? [] : strategy.symbols,
    parameters: type.editable ? { ...textsOf(defaultsOf(type)), ...stored } : stored,
    typed: {},
    description: strategy.description ?? '',
    enabled: strategy.enabled,
  }
}

/** The draft switched to another type: its parameters are that type's, as last typed or by default. */
export function withType(draft: StrategyDraft, type: string): StrategyDraft {
  const typed = { ...draft.typed, [draft.type]: draft.parameters }
  return { ...draft, type, typed, parameters: typed[type] ?? textsOf(defaultsOf(typeOf(type))) }
}

export type DraftField = 'name' | 'type' | 'symbols' | 'description' | `parameter:${string}`

/** What is wrong with the draft, by field; empty when it can be sent. */
export function draftProblems(draft: StrategyDraft): Partial<Record<DraftField, string>> {
  const problems: Partial<Record<DraftField, string>> = {}
  const name = draft.name.trim()
  if (name === '') problems.name = '请填写策略名称'
  else if (name.length > NAME_MAX) problems.name = `名称最多 ${String(NAME_MAX)} 个字符`
  const type = typeOf(draft.type)
  if (draft.type === '') problems.type = '请选择策略类型'
  if (!draft.allSymbols && draft.symbols.length === 0) problems.symbols = '请选择交易对，或选「全部交易对」'
  if (draft.description.trim().length > DESCRIPTION_MAX)
    problems.description = `描述最多 ${String(DESCRIPTION_MAX)} 个字符`
  for (const spec of type.editable ? type.parameters : []) {
    const problem = parameterProblem(spec, draft.parameters[spec.key] ?? '')
    if (problem !== undefined) problems[`parameter:${spec.key}`] = problem
  }
  return problems
}

/** The parameters as the backend stores them: numbers for a registered type, as stored otherwise. */
function parametersOf(draft: StrategyDraft, stored: Readonly<Record<string, unknown>>): Record<string, unknown> {
  const type = typeOf(draft.type)
  if (!type.editable) return { ...stored }
  return Object.fromEntries(type.parameters.map((spec) => [spec.key, Number(draft.parameters[spec.key])]))
}

/**
 * The body of a create, update or validate (`StrategyDTO`). The update carries the strategy's on/off
 * state as it is now: the backend sets the state from the body of an update, too.
 */
export function strategyBody(
  draft: StrategyDraft,
  stored: Readonly<Record<string, unknown>> = {},
): Readonly<Record<string, unknown>> {
  return {
    strategyName: draft.name.trim(),
    strategyType: draft.type,
    symbols: draft.allSymbols ? '*' : draft.symbols.join(','),
    parameters: parametersOf(draft, stored),
    description: draft.description.trim(),
    enabled: draft.enabled,
  }
}
