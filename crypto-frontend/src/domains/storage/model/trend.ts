/**
 * Storage over time (`GET /admin/storage/usage/trend`): a sample every five minutes while the stack
 * runs, newest first, at most 3000 of them (about ten days). A store the backend does not measure has
 * no values and draws no line. When the data volume will be full is estimated from the volume's own
 * samples by a straight-line fit; with less than a day of samples, or a volume not growing, there is
 * no estimate.
 */
import { isRecord, momentIn, numberIn, type Fields } from '@/shared/lib/fields'

export const TREND_RANGES = [
  { days: 1, label: '24 小时' },
  { days: 7, label: '7 天' },
  { days: 30, label: '30 天' },
] as const

export type TrendDays = (typeof TREND_RANGES)[number]['days']

/** The most samples the backend returns, whatever the range. */
export const TREND_SAMPLE_LIMIT = 3000

export interface TrendPoint {
  at: number
  mysql: number | undefined
  clickhouse: number | undefined
  volume: number | undefined
  kafka: number | undefined
  lakehouse: number | undefined
}

const bytesIn = (fields: Fields, name: string): number | undefined => {
  const value = numberIn(fields, name)
  return value !== undefined && value >= 0 ? value : undefined
}

/** The samples, oldest first; a sample without a time is left out. */
export function trendFrom(data: unknown): TrendPoint[] {
  if (!Array.isArray(data) || !data.every(isRecord)) throw new TypeError('The storage trend is not a list of objects.')
  return data
    .flatMap((row) => {
      const at = momentIn(row, 'ts')
      return at === undefined
        ? []
        : [
            {
              at,
              mysql: bytesIn(row, 'mysqlBytes'),
              clickhouse: bytesIn(row, 'clickhouseBytes'),
              volume: bytesIn(row, 'dockerWslBytes'),
              kafka: bytesIn(row, 'kafkaBytes'),
              lakehouse: bytesIn(row, 'lakehouseBytes'),
            },
          ]
    })
    .toSorted((a, b) => a.at - b.at)
}

const DAY_MS = 86_400_000

export type Exhaustion =
  | { kind: 'estimate'; at: number; bytesPerDay: number }
  | { kind: 'too-short' }
  | { kind: 'not-growing'; bytesPerDay: number }
  | { kind: 'unknown' }

/**
 * When the volume reaches `totalBytes` at the rate its samples rise (least squares over time).
 * Undefined capacity or fewer than two samples: unknown.
 */
export function exhaustionOf(points: readonly TrendPoint[], totalBytes: number | undefined): Exhaustion {
  const samples = points.flatMap((point) => (point.volume === undefined ? [] : [{ x: point.at, y: point.volume }]))
  const first = samples[0]
  const last = samples.at(-1)
  if (totalBytes === undefined || first === undefined || last === undefined || samples.length < 2)
    return { kind: 'unknown' }
  if (last.x - first.x < DAY_MS) return { kind: 'too-short' }
  const meanX = samples.reduce((sum, sample) => sum + sample.x, 0) / samples.length
  const meanY = samples.reduce((sum, sample) => sum + sample.y, 0) / samples.length
  const covariance = samples.reduce((sum, sample) => sum + (sample.x - meanX) * (sample.y - meanY), 0)
  const variance = samples.reduce((sum, sample) => sum + (sample.x - meanX) ** 2, 0)
  const slope = variance === 0 ? 0 : covariance / variance
  const bytesPerDay = slope * DAY_MS
  if (slope <= 0) return { kind: 'not-growing', bytesPerDay }
  // The fitted line at the last sample, so one noisy sample does not move the estimate.
  const fittedNow = meanY + slope * (last.x - meanX)
  return { kind: 'estimate', at: last.x + Math.max(0, totalBytes - fittedNow) / slope, bytesPerDay }
}

/** `1536` → `1.50 KB`: 1024 steps, two decimals below 100, none from 100 up; unknown → 「未采集」. */
export function bytesText(bytes: number | undefined): string {
  if (bytes === undefined || !Number.isFinite(bytes)) return '未采集'
  if (bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB'] as const
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit += 1
  }
  return `${value.toFixed(value >= 100 ? 0 : 2)} ${units[unit] ?? 'TB'}`
}
