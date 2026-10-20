import { decimalOf } from './quote'

/** The candle widths the backend serves. */
export type CandleInterval = '1m' | '5m' | '15m' | '1h' | '4h' | '1d'

/** How long each candle width is, in ms. */
export const INTERVAL_MS: Readonly<Record<CandleInterval, number>> = {
  '1m': 60_000,
  '5m': 300_000,
  '15m': 900_000,
  '1h': 3_600_000,
  '4h': 14_400_000,
  '1d': 86_400_000,
}

/** How many candles a historical window shows either side of the one holding its moment. */
const FOCUS_SPAN = 50

export interface FocusWindow {
  /** The moment asked about (epoch ms). */
  at: number
  /** Open time of the candle that holds it. */
  center: number
  start: number
  end: number
  limit: number
}

/**
 * The candles around a moment, for opening the chart at a time someone points to (an alert, a piece of
 * evidence): the candle that holds it and fifty either side. Undefined for a moment that is not a
 * positive whole number of ms.
 */
export function focusWindowOf(at: number, interval: CandleInterval): FocusWindow | undefined {
  if (!Number.isSafeInteger(at) || at <= 0) return undefined
  const width = INTERVAL_MS[interval]
  const center = Math.floor(at / width) * width
  return { at, center, start: center - FOCUS_SPAN * width, end: center + FOCUS_SPAN * width, limit: FOCUS_SPAN * 2 + 1 }
}

/** The candle whose span holds `at` (open ≤ at < open + width), not merely the nearest one. */
export function candleContaining(candles: readonly Candle[], at: number, interval: CandleInterval): Candle | undefined {
  const width = INTERVAL_MS[interval]
  return candles.find((candle) => candle.openTime <= at && at < candle.openTime + width)
}

/** One candle of fused prices (backend MarketDataDTO.KlineData). */
export interface Candle {
  /** When the candle opened (epoch ms). */
  openTime: number
  open: number
  high: number
  low: number
  close: number
  /** How many trades the candle took in, when the backend says. */
  trades: number | undefined
  /** Traded in the base currency, when the backend says. */
  volume: number | undefined
}

function fieldOf(row: object, name: string): unknown {
  return name in row ? Object.getOwnPropertyDescriptor(row, name)?.value : undefined
}

function openTimeOf(value: unknown): number | undefined {
  if (typeof value === 'string') {
    const parsed = Date.parse(value)
    return Number.isNaN(parsed) ? undefined : parsed
  }
  const decimal = decimalOf(value)
  return decimal !== undefined && decimal > 0 ? decimal : undefined
}

function candleOf(row: unknown): Candle | undefined {
  if (typeof row !== 'object' || row === null) return undefined
  const openTime = openTimeOf(fieldOf(row, 'openTime'))
  const [open, high, low, close] = ['open', 'high', 'low', 'close'].map((name) => decimalOf(fieldOf(row, name)))
  if (openTime === undefined || open === undefined || high === undefined || low === undefined || close === undefined)
    return undefined
  // A candle whose range does not hold its open and close is not one.
  if (low <= 0 || high < low || open < low || open > high || close < low || close > high) return undefined
  const trades = decimalOf(fieldOf(row, 'trades'))
  const volume = decimalOf(fieldOf(row, 'volume'))
  return {
    openTime,
    open,
    high,
    low,
    close,
    trades: trades !== undefined && trades >= 0 ? trades : undefined,
    volume: volume !== undefined && volume >= 0 ? volume : undefined,
  }
}

/**
 * The readable candles among `rows`, oldest first, one per open time. Unreadable rows are dropped
 * rather than failing the whole series: a chart with a gap is better than no chart.
 */
export function candlesFrom(rows: readonly unknown[]): Candle[] {
  const byTime = new Map<number, Candle>()
  for (const row of rows) {
    const candle = candleOf(row)
    if (candle !== undefined) byTime.set(candle.openTime, candle)
  }
  return [...byTime.values()].toSorted((a, b) => a.openTime - b.openTime)
}
