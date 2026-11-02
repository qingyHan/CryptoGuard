/**
 * What the chart draws on top of the candles: the model's signals, each on the candle whose span holds
 * it, and the pivot levels as price lines.
 */
import type { PivotLevels, Signal } from '@/domains/analysis'
import { candleContaining, type Candle, type CandleInterval } from '@/domains/market'
import type { ChartMarker, ChartPriceLine } from '@/shared/charts'

export interface PlacedSignal {
  signal: Signal
  /** Open time of the candle that holds it. */
  candle: number
}

/** The signals that fall within a candle on the chart, each with that candle; the rest are left off. */
export function placeSignals(
  signals: readonly Signal[],
  candles: readonly Candle[],
  interval: CandleInterval,
): PlacedSignal[] {
  return signals.flatMap((signal) => {
    const candle = candleContaining(candles, signal.at, interval)
    return candle === undefined ? [] : [{ signal, candle: candle.openTime }]
  })
}

/** A buy under its candle pointing up, a sell above it pointing down, in the rising and falling colours. */
export function signalMarkers(placed: readonly PlacedSignal[]): ChartMarker[] {
  return placed.map(({ signal, candle }) =>
    signal.side === 'buy'
      ? { at: candle, position: 'below', shape: 'arrow-up', tone: 'up', text: '买' }
      : { at: candle, position: 'above', shape: 'arrow-down', tone: 'down', text: '卖' },
  )
}

/** The five pivot levels, resistances in the falling colour and supports in the rising one, outermost thinner. */
export function levelLines(levels: PivotLevels): ChartPriceLine[] {
  const lines: [number | undefined, ChartPriceLine['tone'], string, 1 | 2][] = [
    [levels.resistance2, 'down', 'R2', 1],
    [levels.resistance1, 'down', 'R1', 2],
    [levels.pivot, 'brand', 'PP', 2],
    [levels.support1, 'up', 'S1', 2],
    [levels.support2, 'up', 'S2', 1],
  ]
  return lines.flatMap(([price, tone, title, width]) => (price === undefined ? [] : [{ price, tone, title, width }]))
}

/** The mark on the candle that holds the moment a reader was sent to look at. */
export const momentMarker = (candle: number): ChartMarker => ({
  at: candle,
  position: 'on',
  shape: 'circle',
  tone: 'warning',
  text: '目标时刻',
})
