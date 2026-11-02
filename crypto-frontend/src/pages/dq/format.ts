/** How the workbench writes its figures; an unknown figure is said as such, never as zero. */
import { formatNumber } from '@/shared/lib/format'

export const countText = (value: number | undefined): string => (value === undefined ? '—' : formatNumber(value, 0))

/** A quality score 0–1, three decimals. */
export const scoreText = (value: number | undefined): string => (value === undefined ? '—' : value.toFixed(3))

/** Milliseconds under a second, then seconds with one decimal. */
export function latencyText(ms: number | undefined): string {
  if (ms === undefined) return '—'
  return ms < 1_000 ? `${String(ms)}ms` : `${(ms / 1_000).toFixed(1)}s`
}

export const sigmaText = (value: number | undefined): string => (value === undefined ? '—' : `${value.toFixed(2)}σ`)

/** A price as reported, up to 8 decimals without trailing zeros. */
export const priceText = (value: number | undefined): string =>
  value === undefined ? '—' : value.toLocaleString('en-US', { maximumFractionDigits: 8 })

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

const CLOCK = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })

export const timeText = (at: number | undefined): string => (at === undefined ? '—' : TIME.format(at))

/** The hour and minute only, for when something ends today or soon. */
export const clockText = (at: number): string => CLOCK.format(at)
