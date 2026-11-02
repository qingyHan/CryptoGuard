/**
 * Candidates: pairs the exchange mapping centre (`instrument_dim`) knows, with the exchanges that list
 * them and those where the listing is switched on. A candidate becomes collectable once imported into
 * the configuration; switching one off in the mapping centre switches it off on every exchange.
 */
import { booleanIn, countIn, isRecord, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

export interface Candidate {
  symbol: string
  baseCurrency: string | undefined
  quoteCurrency: string | undefined
  /** Switched on in the mapping centre (on some exchange). */
  enabled: boolean | undefined
  /** Exchanges where the listing is switched on. */
  activeExchanges: readonly string[]
  /** Every exchange that lists it. */
  allExchanges: readonly string[]
}

export interface QuoteCurrency {
  quoteCurrency: string
  symbolCount: number | undefined
  exchangeCount: number | undefined
}

/** Exchange names from whatever the backend sends: a list of names, or nothing usable (then none). */
export function exchangesOf(value: unknown): string[] {
  return Array.isArray(value)
    ? value.flatMap((item: unknown) => (typeof item === 'string' && item.trim() !== '' ? [item.trim()] : []))
    : []
}

/** `['OKX', 'Binance']` → `OKX/Binance`. */
export const exchangesText = (exchanges: readonly string[]): string => exchanges.join('/')

function candidateFrom(fields: Fields): Candidate | undefined {
  const symbol = textIn(fields, 'symbol')
  if (symbol === undefined) return undefined
  const all = exchangesOf(fields['allExchanges'])
  return {
    symbol,
    baseCurrency: textIn(fields, 'baseCurrency'),
    quoteCurrency: textIn(fields, 'quoteCurrency'),
    enabled: booleanIn(fields, 'enabled'),
    activeExchanges: exchangesOf(fields['activeExchanges']),
    allExchanges: all.length > 0 ? all : exchangesOf(fields['exchanges']),
  }
}

const listOf = (data: unknown, what: string): Fields[] => {
  if (!Array.isArray(data) || !data.every(isRecord)) throw new TypeError(`The ${what} are not a list of objects.`)
  return recordsIn({ list: data }, 'list')
}

/** `GET /symbol-config/candidates`. */
export const candidatesFrom = (data: unknown): Candidate[] =>
  listOf(data, 'candidates').flatMap((row) => candidateFrom(row) ?? [])

/** `GET /symbol-config/quote-currencies`. */
export const quoteCurrenciesFrom = (data: unknown): QuoteCurrency[] =>
  listOf(data, 'quote currencies').flatMap((row) => {
    const quoteCurrency = textIn(row, 'quoteCurrency')
    return quoteCurrency === undefined
      ? []
      : [{ quoteCurrency, symbolCount: countIn(row, 'symbolCount'), exchangeCount: countIn(row, 'exchangeCount') }]
  })

/** `PATCH /symbol-config/candidates/{symbol}/status`: the state the backend applied. */
export function candidateStatusFrom(data: unknown): boolean {
  const enabled = isRecord(data) ? booleanIn(data, 'enabled') : undefined
  if (enabled === undefined) throw new TypeError('The candidate status answer has no state.')
  return enabled
}
