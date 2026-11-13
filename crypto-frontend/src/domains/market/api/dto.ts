/**
 * The fused price response (MarketRealtimeController.getPrice with source=fused). Only the symbol is
 * required here: the numbers arrive as numbers, strings or typed BigDecimals, and the model reads
 * them (model/quote.ts), dropping whatever it cannot read rather than the whole snapshot. Read by hand
 * rather than with zod: every field but the symbol is passed on as it came.
 */
import type { FusedSnapshot } from '../model/quote'

export function fusedSnapshotOf(data: unknown): FusedSnapshot {
  if (
    typeof data !== 'object' ||
    data === null ||
    !('symbol' in data) ||
    typeof data.symbol !== 'string' ||
    data.symbol === ''
  ) {
    throw new TypeError('The fused price response has no symbol.')
  }
  const field = (name: string): unknown =>
    name in data ? Object.getOwnPropertyDescriptor(data, name)?.value : undefined
  return {
    symbol: data.symbol,
    price: field('price'),
    timestamp: field('timestamp'),
    changePercent: field('changePercent'),
    sourcePrices: field('sourcePrices'),
    sourceTrust: field('sourceTrust'),
    sourceRollingTrust: field('sourceRollingTrust'),
    sourceEventTimes: field('sourceEventTimes'),
    quoteOrigin: field('quoteOrigin'),
    confidence: field('confidence'),
    connectedSourceCount: field('connectedSourceCount'),
    selectedSourceCount: field('selectedSourceCount'),
    sourceWeights: field('sourceWeights'),
    thresholds: field('thresholds'),
    availability: field('availability'),
    validUntil: field('validUntil'),
    generatedAt: field('generatedAt'),
  }
}

/**
 * The rows of a candle response: `data.data`, a list. Both candle endpoints answer this way
 * (MarketRealtimeController.getKline, MarketDataController.getKlineData).
 */
export function candleRowsOf(data: unknown): unknown[] {
  if (typeof data !== 'object' || data === null || !('data' in data) || !Array.isArray(data.data)) {
    throw new TypeError('The candle response has no list of candles.')
  }
  return data.data
}

/** The rows of the market list (MarketRealtimeController.getMarketList): a list, or the answer is not one. */
export function tickerRowsOf(data: unknown): unknown[] {
  if (!Array.isArray(data)) throw new TypeError('The market list is not a list.')
  return data
}

/** The pairs a user follows (UserSymbolController.getSymbols). */
export function watchlistOf(data: unknown): {
  selected: unknown[]
  available: unknown[]
  maxSelectable: unknown
} {
  if (
    typeof data !== 'object' ||
    data === null ||
    !('selectedSymbols' in data) ||
    !Array.isArray(data.selectedSymbols)
  ) {
    throw new TypeError('The watchlist has no list of selected pairs.')
  }
  const available = 'availableSymbols' in data && Array.isArray(data.availableSymbols) ? data.availableSymbols : []
  const maxSelectable = 'maxSelectable' in data ? data.maxSelectable : undefined
  return { selected: data.selectedSymbols, available, maxSelectable }
}

/** The followed pairs a save or a custom add answers with. */
export function selectedSymbolsOf(data: unknown): unknown[] {
  if (
    typeof data !== 'object' ||
    data === null ||
    !('selectedSymbols' in data) ||
    !Array.isArray(data.selectedSymbols)
  ) {
    throw new TypeError('The answer has no list of followed pairs.')
  }
  return data.selectedSymbols
}

/** The pair a custom add settled on, as the backend normalized it. */
export function addedSymbolOf(data: unknown): unknown {
  return typeof data === 'object' && data !== null && 'addedSymbol' in data ? data.addedSymbol : undefined
}

/** The quote currencies, each `{ quoteCurrency }`; any entry without one makes the list unusable. */
export function quoteCurrenciesOf(data: unknown): string[] {
  if (!Array.isArray(data)) throw new TypeError('The quote currencies are not a list.')
  return data.map((entry: unknown) => {
    const value =
      typeof entry === 'object' && entry !== null && 'quoteCurrency' in entry ? entry.quoteCurrency : undefined
    if (typeof value !== 'string' || value.trim() === '') throw new TypeError('A quote currency has no name.')
    return value.trim().toUpperCase()
  })
}
