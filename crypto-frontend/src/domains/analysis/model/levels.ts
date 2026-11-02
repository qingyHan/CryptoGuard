/**
 * Classic pivot points (AnalysisService): from the highest high H, lowest low L and latest close C of
 * the last few hours of 1-minute candles, PP = (H + L + C) / 3, R1 = 2PP − L, S1 = 2PP − H,
 * R2 = PP + (H − L), S2 = PP − (H − L). A level that is not a positive price is left out.
 */

export interface PivotLevels {
  pivot: number | undefined
  resistance1: number | undefined
  resistance2: number | undefined
  support1: number | undefined
  support2: number | undefined
}

const priceOf = (value: unknown): number | undefined =>
  typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : undefined

export function pivotLevelsFrom(field: (name: string) => unknown): PivotLevels {
  return {
    pivot: priceOf(field('pivotPoint') ?? field('pivot')),
    resistance1: priceOf(field('resistance') ?? field('resistance1')),
    resistance2: priceOf(field('resistance2')),
    support1: priceOf(field('support') ?? field('support1')),
    support2: priceOf(field('support2')),
  }
}

/** Hours of 1-minute candles the levels are worked out over, by chart interval: about what the chart shows. */
export const LEVEL_HOURS: Readonly<Record<string, number>> = {
  '1m': 2,
  '5m': 8,
  '15m': 24,
  '1h': 120,
  '4h': 480,
  '1d': 720,
}
