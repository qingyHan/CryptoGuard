/** How the arbitrage page writes its figures; an unknown figure is said as such, never as zero. */
import { formatNumber } from '@/shared/lib/format'

/** A value already in percent: `0.42` → `0.42%`; unknown → 「—」; 0 stays `0.00%`. */
export const pctText = (value: number | undefined): string => (value === undefined ? '—' : `${formatNumber(value, 2)}%`)

/** A price in US dollars with 2 to 6 decimals; unknown → 「—」. */
export function priceText(value: number | undefined): string {
  if (value === undefined) return '—'
  return `$${value.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 6 })}`
}

/** How long the spread lasted: milliseconds under a second, then seconds (whole from ten up). */
export function durationText(ms: number | undefined): string {
  if (ms === undefined) return '未知'
  if (ms < 1_000) return `${String(ms)}ms`
  return ms >= 10_000 ? `${String(Math.round(ms / 1_000))}s` : `${(ms / 1_000).toFixed(1)}s`
}

export const exchangeCountText = (count: number | undefined): string =>
  count === undefined ? '未知' : `${String(count)} 所`

/** A confidence 0–1 as a whole percentage. */
export const confidenceText = (value: number | undefined): string =>
  value === undefined ? '—' : `${String(Math.round(value * 100))}%`

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

export const timeText = (at: number | undefined): string => (at === undefined ? '—' : TIME.format(at))

/**
 * How a net spread reads: worth acting on above 0.3%, thin between 0 and 0.3%, nothing at or below 0.
 * The colour repeats what the number says; it never stands alone.
 */
export function netTone(net: number | undefined): string {
  if (net === undefined) return 'text-text-2'
  if (net > 0.3) return 'font-semibold text-up-fg'
  return net > 0 ? 'font-medium text-warning-fg' : 'text-text-3'
}
