/**
 * Number formatting for every reading in the application, in one place (03 §1): fixed decimals,
 * grouped thousands, a real minus sign, and an explicit sign where the direction is the point.
 */

const formatters = new Map<number, Intl.NumberFormat>()

function formatterFor(digits: number): Intl.NumberFormat {
  let formatter = formatters.get(digits)
  if (formatter === undefined) {
    formatter = new Intl.NumberFormat('en-US', { minimumFractionDigits: digits, maximumFractionDigits: digits })
    formatters.set(digits, formatter)
  }
  return formatter
}

/** `67412.5` → `67,412.50`. Negative numbers use the typographic minus (U+2212), not a hyphen. */
export function formatNumber(value: number, digits = 2): string {
  const text = formatterFor(digits).format(Math.abs(value))
  return value < 0 && text !== formatterFor(digits).format(0) ? `−${text}` : text
}

/** Always signed: `+0.82`, `−1.32`, and `0.00` for zero (no direction). */
export function formatSigned(value: number, digits = 2): string {
  const text = formatNumber(value, digits)
  return value > 0 && text !== formatNumber(0, digits) ? `+${text}` : text
}

/** The direction a change reads as once rounded to `digits`: a change that rounds to zero is flat. */
export function directionOf(value: number, digits = 2): 'up' | 'down' | 'flat' {
  const rounded = formatNumber(Math.abs(value), digits)
  if (rounded === formatNumber(0, digits)) return 'flat'
  return value > 0 ? 'up' : 'down'
}

/** A length of time in the largest whole unit: "12 秒", "3 分钟", "2 小时", "4 天". */
export function formatDuration(ms: number): string {
  const seconds = Math.max(0, Math.round(ms / 1_000))
  if (seconds < 60) return `${String(seconds)} 秒`
  if (seconds < 3_600) return `${String(Math.floor(seconds / 60))} 分钟`
  if (seconds < 86_400) return `${String(Math.floor(seconds / 3_600))} 小时`
  return `${String(Math.floor(seconds / 86_400))} 天`
}

/** How long ago `at` was, from `now`: "刚刚", "12 秒前", "3 分钟前", "2 小时前", "4 天前". */
export const formatAge = (at: number, now: number): string =>
  now - at < 1_500 ? '刚刚' : `${formatDuration(now - at)}前`

/** A share 0–1 as a percentage: `0.3077` → `30.8%`. */
export const formatPercent = (share: number, digits = 1): string => `${formatNumber(share * 100, digits)}%`
