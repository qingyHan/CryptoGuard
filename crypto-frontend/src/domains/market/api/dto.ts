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
  }
}

/** The rows of a candle response (MarketRealtimeController.getKline): `data.data`, a list. */
export function candleRowsOf(data: unknown): unknown[] {
  if (typeof data !== 'object' || data === null || !('data' in data) || !Array.isArray(data.data)) {
    throw new TypeError('The candle response has no list of candles.')
  }
  return data.data
}
