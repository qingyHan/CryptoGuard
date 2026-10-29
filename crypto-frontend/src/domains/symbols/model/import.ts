/**
 * Importing candidates into the configuration (`POST /symbol-config/batch-import`). The backend checks
 * every pair against one quote currency per request and refuses a request without one, so the chosen
 * candidates are sent grouped by their quote currency. Each pair can be checked first
 * (`POST /symbol-config/validate`, which refuses an invalid pair with the reason); the outcome keeps
 * what was imported, skipped as already configured, and refused with its reason.
 */
import { countIn, isRecord, textsIn, type Fields } from '@/shared/lib/fields'

import type { Candidate } from './candidate'

export interface ImportGroup {
  quoteCurrency: string
  symbols: readonly string[]
}

export interface ImportOutcome {
  imported: readonly string[]
  skipped: readonly string[]
  /** Pair → why the backend refused it. */
  invalid: ReadonlyMap<string, string>
}

/** The chosen candidates, by quote currency (each once, in the order chosen); one without a quote currency cannot be sent. */
export function importGroups(candidates: readonly Candidate[]): { groups: ImportGroup[]; unsendable: string[] } {
  const groups = new Map<string, string[]>()
  const unsendable: string[] = []
  for (const candidate of candidates) {
    const quote = candidate.quoteCurrency?.toUpperCase()
    if (quote === undefined) {
      unsendable.push(candidate.symbol)
      continue
    }
    const symbols = groups.get(quote) ?? []
    if (!symbols.includes(candidate.symbol)) symbols.push(candidate.symbol)
    groups.set(quote, symbols)
  }
  return { groups: [...groups].map(([quoteCurrency, symbols]) => ({ quoteCurrency, symbols })), unsendable }
}

/** The body of one import request: the pairs are switched on and collected, as the import has always done. */
export const importBody = (group: ImportGroup): Readonly<Record<string, unknown>> => ({
  symbols: group.symbols,
  quoteCurrency: group.quoteCurrency,
  isActive: true,
  collectEnabled: true,
})

function invalidOf(fields: Fields): Map<string, string> {
  const value = fields['invalidSymbols']
  if (!isRecord(value)) return new Map()
  return new Map(
    Object.entries(value).map(([symbol, reason]) => [symbol, typeof reason === 'string' ? reason : '无效']),
  )
}

/** One request's answer; the counts must agree with the lists or the answer is not trusted. */
export function importOutcomeFrom(data: unknown): ImportOutcome {
  if (!isRecord(data)) throw new TypeError('The import answer is not an object.')
  const outcome = {
    imported: textsIn(data, 'importedSymbols'),
    skipped: textsIn(data, 'skippedSymbols'),
    invalid: invalidOf(data),
  }
  if (
    countIn(data, 'importedCount') !== outcome.imported.length ||
    countIn(data, 'skippedCount') !== outcome.skipped.length ||
    countIn(data, 'invalidCount') !== outcome.invalid.size
  ) {
    throw new TypeError('The import answer counts do not match its lists.')
  }
  return outcome
}

/** Several requests' answers as one. */
export const joinOutcomes = (outcomes: readonly ImportOutcome[]): ImportOutcome => ({
  imported: outcomes.flatMap((outcome) => outcome.imported),
  skipped: outcomes.flatMap((outcome) => outcome.skipped),
  invalid: new Map(outcomes.flatMap((outcome) => [...outcome.invalid])),
})

/** The outcome as text to copy: one line per pair. */
export function outcomeText(outcome: ImportOutcome): string {
  return [
    ...outcome.imported.map((symbol) => `${symbol}\t新增`),
    ...outcome.skipped.map((symbol) => `${symbol}\t已存在，跳过`),
    ...[...outcome.invalid].map(([symbol, reason]) => `${symbol}\t无效：${reason}`),
  ].join('\n')
}
