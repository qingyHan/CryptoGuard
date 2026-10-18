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
