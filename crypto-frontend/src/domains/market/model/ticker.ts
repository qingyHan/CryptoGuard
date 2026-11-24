/**
 * The 24-hour market of each tracked pair (backend MarketRealtimeController.getMarketList): its latest
 * price and the day's change, range and volume.
 */
import { decimalOf, isNewer, quoteInstantOf, quoteValidityOf, type QuoteUpdate, type QuoteValidity } from './quote'
import { normalizeSymbol } from './symbol'

export interface Ticker extends QuoteValidity {
  symbol: string
  price: number | undefined
  /** Change over 24 hours in percent; undefined when the backend does not say. */
  change24h: number | undefined
  high24h: number | undefined
  low24h: number | undefined
  /** Traded in the base currency. */
  volume24h: number | undefined
  /** Traded in the quote currency. */
  quoteVolume24h: number | undefined
  /** When the price was taken (epoch ms), when known. */
  at: number | undefined
}

function fieldOf(row: object, name: string): unknown {
  return name in row ? Object.getOwnPropertyDescriptor(row, name)?.value : undefined
}

const positive = (value: number | undefined): number | undefined =>
  value !== undefined && value > 0 ? value : undefined
const nonNegative = (value: number | undefined): number | undefined =>
  value !== undefined && value >= 0 ? value : undefined

function tickerOf(row: unknown): Ticker | undefined {
  if (typeof row !== 'object' || row === null) return undefined
  const raw = fieldOf(row, 'symbol')
  const symbol = typeof raw === 'string' ? normalizeSymbol(raw) : undefined
  const price = positive(decimalOf(fieldOf(row, 'price') ?? fieldOf(row, 'lastPrice')))
  if (symbol === undefined || price === undefined) return undefined
  return {
    ...quoteValidityOf({
      availability: fieldOf(row, 'availability'),
      generatedAt: fieldOf(row, 'generatedAt'),
      validUntil: fieldOf(row, 'validUntil'),
    }),
    symbol,
    price,
    change24h: decimalOf(fieldOf(row, 'change24h')),
    high24h: positive(decimalOf(fieldOf(row, 'high24h'))),
    low24h: positive(decimalOf(fieldOf(row, 'low24h'))),
    volume24h: nonNegative(decimalOf(fieldOf(row, 'volume24h') ?? fieldOf(row, 'volume'))),
    quoteVolume24h: nonNegative(decimalOf(fieldOf(row, 'quoteVolume24h'))),
    at: quoteInstantOf(fieldOf(row, 'timestamp')),
  }
}

/** The readable rows, one per pair (the first wins); a row without a positive price is left out. */
export function tickersFrom(rows: readonly unknown[]): Ticker[] {
  const bySymbol = new Map<string, Ticker>()
  for (const row of rows) {
    const ticker = tickerOf(row)
    if (ticker !== undefined && !bySymbol.has(ticker.symbol)) bySymbol.set(ticker.symbol, ticker)
  }
  return [...bySymbol.values()]
}

/**
 * The ticker with the pushed quote's price when the push is newer (a slow list answer must not undo a
 * newer push, and a push without a time never replaces a timed price). The 24-hour figures stay the
 * list's: a push carries no 24-hour change.
 */
export function withPush(ticker: Ticker, pushed: QuoteUpdate | undefined): Ticker {
  if (pushed === undefined || !isNewer(pushed, { ...ticker, change5m: undefined, sources: [], excluded: [] }))
    return ticker
  return {
    ...ticker,
    price: pushed.price,
    at: pushed.at,
    availability: pushed.availability,
    validUntil: pushed.validUntil,
    generatedAt: pushed.generatedAt,
  }
}

/** How many pairs rose and fell over 24 hours; unchanged and unknown pairs count as neither. */
export function movesOf(tickers: readonly Ticker[]): { up: number; down: number } {
  const changes = tickers.map((ticker) => ticker.change24h).filter((change) => change !== undefined)
  return { up: changes.filter((change) => change > 0).length, down: changes.filter((change) => change < 0).length }
}
