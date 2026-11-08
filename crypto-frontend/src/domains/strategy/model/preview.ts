/**
 * How often a strategy would have fired (POST /strategies/preview, FR-42): the backend replays the last
 * hours of one-minute candles with the engine's own checks and its five-minute cooldown.
 */
import { countIn, isRecord, momentIn, textIn } from '@/shared/lib/fields'

export interface StrategyPreview {
  symbol: string
  hours: number
  /** Candles replayed. */
  bars: number
  hits: number
  /** When it fired (epoch ms), the first hundred. */
  hitTimes: readonly number[]
  /** False when candles, or the history a check needs, were missing: the count may then be too low. */
  complete: boolean
  /** How the backend replayed it, in its words. */
  basis: string | undefined
}

export function previewOf(data: unknown): StrategyPreview {
  const symbol = isRecord(data) ? textIn(data, 'symbol') : undefined
  const hours = isRecord(data) ? countIn(data, 'hours') : undefined
  const bars = isRecord(data) ? countIn(data, 'bars') : undefined
  const hits = isRecord(data) ? countIn(data, 'hits') : undefined
  if (!isRecord(data) || symbol === undefined || hours === undefined || bars === undefined || hits === undefined)
    throw new TypeError('The preview lacks its pair, window or counts.')
  if (typeof data['complete'] !== 'boolean' || !Array.isArray(data['hitTimes']))
    throw new TypeError('The preview lacks whether it is complete, or its times.')
  const hitTimes = data['hitTimes'].map((raw: unknown) => {
    const at = momentIn({ at: raw }, 'at')
    if (at === undefined) throw new TypeError('A preview time is not a moment.')
    return at
  })
  return { symbol, hours, bars, hits, hitTimes, complete: data['complete'], basis: textIn(data, 'basis') }
}
