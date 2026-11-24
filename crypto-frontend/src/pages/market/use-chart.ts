import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'

import { analysisQueries, LEVEL_HOURS, servesSignals, type ModelSignals, type PivotLevels } from '@/domains/analysis'
import { focusWindowOf, marketQueries, type Candle, type CandleInterval, type FocusWindow } from '@/domains/market'
import { useView, type View } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { readChartOverlay, saveChartOverlay, type ChartOverlay } from '@/shared/lib/storage'

/** How many candles the live chart reads: enough to scroll back a while at any interval. */
const CANDLES = 200

/** A moment written in the address: a positive whole number of ms, as a number or as digits. */
export function momentOf(at: number | string | undefined): number | undefined {
  const value = typeof at === 'string' && /^\d+$/.test(at) ? Number(at) : at
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : undefined
}

export interface ChartReads {
  /** The window around the moment asked about; undefined on the live chart. */
  window: FocusWindow | undefined
  candles: View<Candle[]>
  /** Reads the candles again (the past window's retry). */
  retry: () => void
  signals: View<ModelSignals>
  levels: View<PivotLevels>
  /** Hours of 1-minute candles the levels are worked out over. */
  levelHours: number
  shown: Readonly<Record<ChartOverlay, boolean>>
  show: (overlay: ChartOverlay, shown: boolean) => void
}

/**
 * The chart's reads: the latest candles, or the window around a moment in the past, and the model's
 * signals and the pivot levels. Overlays belong to the live chart only: a past window shows the moment
 * asked about instead. Turning an overlay off hides it and keeps what was read.
 */
export function useChartReads(
  platform: Platform,
  symbol: string,
  interval: CandleInterval,
  at: number | undefined,
): ChartReads {
  const window = at === undefined ? undefined : focusWindowOf(at, interval)
  const live = useQuery({
    ...marketQueries.candles(platform, symbol, CANDLES, interval),
    enabled: window === undefined,
  })
  const past = useQuery(marketQueries.candleWindow(platform, symbol, interval, window))
  const levelHours = LEVEL_HOURS[interval] ?? 24
  // Only the timeframes the backend writes signals for are asked for; it refuses the others.
  const signals = useQuery({
    ...analysisQueries.signals(platform, symbol, interval),
    enabled: window === undefined && servesSignals(interval),
  })
  const levels = useQuery({ ...analysisQueries.levels(platform, symbol, levelHours), enabled: window === undefined })
  const [shown, setShown] = useState(() => ({
    signals: readChartOverlay('signals'),
    levels: readChartOverlay('levels'),
  }))
  const candles = window === undefined ? live : past
  return {
    window,
    candles: useView(candles),
    retry: () => {
      void candles.refetch()
    },
    signals: useView(signals),
    levels: useView(levels),
    levelHours,
    shown,
    show: (overlay, next) => {
      saveChartOverlay(overlay, next)
      setShown((current) => ({ ...current, [overlay]: next }))
    },
  }
}
