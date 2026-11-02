/** How the analysis page writes its figures; an unknown figure is said as such, never as zero. */
import { formatNumber, formatSigned } from '@/shared/lib/format'

export const UNKNOWN = '未提供'

/** A price: two decimals from 100 up, more below so small prices keep their detail. */
export function priceText(value: number | undefined): string {
  if (value === undefined) return UNKNOWN
  const digits = Math.abs(value) >= 100 ? 2 : Math.abs(value) >= 1 ? 4 : 6
  return formatNumber(value, digits)
}

export const numberText = (value: number | undefined, digits = 2): string =>
  value === undefined ? UNKNOWN : formatNumber(value, digits)

/** A whole count, grouped. */
export const countText = (value: number | undefined): string => (value === undefined ? UNKNOWN : formatNumber(value, 0))

/** A share (0–1) as a percentage. */
export const shareText = (value: number | undefined, digits = 1): string =>
  value === undefined ? UNKNOWN : `${formatNumber(value * 100, digits)}%`

/** A value the backend already writes in percent. */
export const percentText = (value: number | undefined, digits = 2): string =>
  value === undefined ? UNKNOWN : `${formatNumber(value, digits)}%`

/** Basis points, signed. */
export const bpsText = (value: number | undefined): string =>
  value === undefined ? UNKNOWN : `${formatSigned(value)} bps`

/** US dollars, compact: `$1.25M`, `−$830.00K`. */
export function usdText(value: number | undefined, signed = false): string {
  if (value === undefined) return UNKNOWN
  const size = Math.abs(value)
  const [scaled, unit] = size >= 1e6 ? [size / 1e6, 'M'] : size >= 1e3 ? [size / 1e3, 'K'] : [size, '']
  const sign = value < 0 ? '−' : signed && value > 0 ? '+' : ''
  return `${sign}$${formatNumber(scaled)}${unit}`
}

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

export const timeText = (at: number | undefined): string => (at === undefined ? '时间未知' : TIME.format(at))

/** Readings older than this are said to be stale: the panels around them are live. */
export const STALE_AFTER_MS = 2 * 3_600_000
