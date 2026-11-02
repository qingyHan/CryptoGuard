/**
 * The pairs a user follows, in their order (UserSymbolPreferenceService), and the pairs they may pick
 * from. The backend allows at most `maxSelectable` (20).
 */
import { normalizeSymbol, partsOf } from './symbol'

export interface WatchablePair {
  symbol: string
  /** As the backend names it, e.g. `比特币/USDT`; the symbol when it gives none. */
  name: string
  base: string
  quote: string
}

export interface Watchlist {
  /** Followed pairs, in the user's order, each once. */
  selected: readonly string[]
  available: readonly WatchablePair[]
  maxSelectable: number
}

const DEFAULT_MAX_SELECTABLE = 20

function fieldOf(value: object, name: string): unknown {
  return name in value ? Object.getOwnPropertyDescriptor(value, name)?.value : undefined
}

const textOf = (value: object, name: string): string | undefined => {
  const raw = fieldOf(value, name)
  return typeof raw === 'string' && raw.trim() !== '' ? raw.trim() : undefined
}

function pairOf(value: unknown): WatchablePair | undefined {
  if (typeof value !== 'object' || value === null) return undefined
  const raw = textOf(value, 'symbol')
  const symbol = raw === undefined ? undefined : normalizeSymbol(raw)
  if (symbol === undefined) return undefined
  const parts = partsOf(symbol)
  return {
    symbol,
    name: textOf(value, 'displayName') ?? symbol,
    base: textOf(value, 'baseCurrency')?.toUpperCase() ?? parts.base,
    quote: textOf(value, 'quoteCurrency')?.toUpperCase() ?? parts.quote,
  }
}

export function watchlistFrom(raw: { selected: unknown[]; available: unknown[]; maxSelectable: unknown }): Watchlist {
  const selected = [
    ...new Set(
      raw.selected.flatMap((value) => {
        const symbol = typeof value === 'string' ? normalizeSymbol(value) : undefined
        return symbol === undefined ? [] : [symbol]
      }),
    ),
  ]
  const available = raw.available.flatMap((value) => {
    const pair = pairOf(value)
    return pair === undefined ? [] : [pair]
  })
  const max = raw.maxSelectable
  return {
    selected,
    available,
    maxSelectable: typeof max === 'number' && Number.isSafeInteger(max) && max > 0 ? max : DEFAULT_MAX_SELECTABLE,
  }
}
