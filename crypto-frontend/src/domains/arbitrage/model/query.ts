/**
 * Which opportunities the page shows, as the address holds it: every condition applies as soon as it
 * is chosen, and reading, refreshing and filtering pushes use only what the address says. A condition
 * the address holds but cannot be read falls back to its default instead of failing the page.
 */
import { normalizeSymbol } from '@/domains/market/model'

import { netOf, type Opportunity, type Route } from './opportunity'

/** Hours of history the backend can look back over. */
export const WINDOWS = [6, 24, 72, 168] as const
type ArbitrageWindow = (typeof WINDOWS)[number]

/** Rows asked for; the backend's summary counts a larger sample. */
export const ROW_LIMIT = 120

/** The exchanges always offered, as the backend writes them (lower case), besides those seen in the data. */
export const KNOWN_EXCHANGES = ['binance', 'okx', 'bybit'] as const

export interface ArbitrageQuery {
  symbol: string | undefined
  /** Either leg on this exchange. */
  exchange: string | undefined
  /** Exactly this route; replaces `exchange`. */
  route: Route | undefined
  /** The least net spread, in percent; 0 for none. */
  minNet: number
  hours: ArbitrageWindow
}

/** The address as the route keeps it: text, read here. */
export interface ArbitrageSearch {
  symbol?: string | undefined
  exchange?: string | undefined
  /** Where the route buys (its cheaper exchange). */
  buy?: string | undefined
  /** Where the route sells (its dearer exchange). */
  sell?: string | undefined
  min?: string | undefined
  hours?: string | undefined
}

const DEFAULT_HOURS: ArbitrageWindow = 24

/** An exchange from the address, in lower case as the backend matches it (exactly, for the independent job). */
const exchangeOf = (text: string | undefined): string | undefined => {
  const name = text?.trim().toLowerCase()
  return name !== undefined && /^[a-z0-9_.-]{2,32}$/.test(name) ? name : undefined
}

/** The query an address asks for. */
export function arbitrageQueryOf(search: ArbitrageSearch): ArbitrageQuery {
  const buy = exchangeOf(search.buy)
  const sell = exchangeOf(search.sell)
  const route = buy !== undefined && sell !== undefined && buy !== sell ? { low: buy, high: sell } : undefined
  const min = Number(search.min)
  return {
    symbol: search.symbol === undefined ? undefined : normalizeSymbol(search.symbol),
    exchange: route === undefined ? exchangeOf(search.exchange) : undefined,
    route,
    minNet: Number.isFinite(min) && min > 0 && min <= 10 ? min : 0,
    hours: WINDOWS.find((each) => String(each) === search.hours) ?? DEFAULT_HOURS,
  }
}

/** The address for a query: defaults are left out, so the plain address is the default view. */
export function arbitrageSearchOf(query: ArbitrageQuery): ArbitrageSearch {
  return {
    symbol: query.symbol,
    exchange: query.exchange,
    buy: query.route?.low,
    sell: query.route?.high,
    min: query.minNet > 0 ? String(query.minNet) : undefined,
    hours: query.hours === DEFAULT_HOURS ? undefined : String(query.hours),
  }
}

/** Whether any condition narrows the view beyond its window. */
export const hasConditions = (query: ArbitrageQuery): boolean =>
  query.symbol !== undefined || query.exchange !== undefined || query.route !== undefined || query.minNet > 0

/**
 * The backend's parameters. It filters on one exchange only, so a route is asked for by its buying
 * exchange and narrowed here (`matches`). Its `minSpreadPct` compares each source's own spread, gross
 * or net; a net spread is never larger than its gross one, so nothing with enough net spread is lost,
 * and the net condition is applied here as well.
 */
export function requestParams(query: ArbitrageQuery): Readonly<Record<string, string>> {
  const params: Record<string, string> = { recentHours: String(query.hours), limit: String(ROW_LIMIT) }
  if (query.symbol !== undefined) params['symbol'] = query.symbol
  const exchange = query.route?.low ?? query.exchange
  if (exchange !== undefined) params['exchange'] = exchange
  if (query.minNet > 0) params['minSpreadPct'] = String(query.minNet)
  return params
}

const same = (a: string | undefined, b: string): boolean => a?.toLowerCase() === b.toLowerCase()

/** Whether an opportunity, read or pushed, meets the query's conditions. */
export function matches(item: Opportunity, query: ArbitrageQuery): boolean {
  if (query.symbol !== undefined && item.symbol !== query.symbol) return false
  if (
    query.exchange !== undefined &&
    !same(item.low.exchange, query.exchange) &&
    !same(item.high.exchange, query.exchange)
  )
    return false
  if (
    query.route !== undefined &&
    !(same(item.low.exchange, query.route.low) && same(item.high.exchange, query.route.high))
  )
    return false
  if (query.minNet > 0) {
    const net = netOf(item)
    if (net === undefined || net < query.minNet) return false
  }
  return true
}

/**
 * Pushed opportunities over read ones: newest first, a pushed copy replacing the read row of the same
 * business key, at most `ROW_LIMIT` rows. A push without a spread does not wipe the read row's: the
 * read row stays, marked as pushed.
 */
export function mergeLive(read: readonly Opportunity[], pushed: readonly Opportunity[]): Opportunity[] {
  const byKey = new Map(read.map((item) => [item.key, item]))
  const shown = pushed.map((item) => {
    const readCopy = byKey.get(item.key)
    return item.spreadMissing && readCopy !== undefined ? { ...readCopy, live: true } : item
  })
  const keys = new Set(pushed.map((item) => item.key))
  return [...shown, ...read.filter((item) => !keys.has(item.key))].slice(0, ROW_LIMIT)
}
