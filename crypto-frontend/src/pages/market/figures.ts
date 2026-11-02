import { formatNumber, formatSigned } from '@/shared/lib/format'

/** Price digits: a pair worth a dollar or more quotes to the cent; cheaper ones need more. */
export function digitsFor(price: number): number {
  if (price >= 1) return 2
  return price >= 0.01 ? 4 : 6
}

/** The colour of a change: rising, falling, or neutral when it rounds to zero. */
export const changeTone = (change: number): string =>
  formatSigned(change, 2) === formatSigned(0, 2) ? 'text-text-2' : change > 0 ? 'text-up-fg' : 'text-down-fg'

/** Large amounts in 万 and 亿, the way Chinese market screens read them. */
export function formatAmount(value: number): string {
  if (value >= 1e8) return `${(value / 1e8).toFixed(2)} 亿`
  if (value >= 1e4) return `${(value / 1e4).toFixed(2)} 万`
  return formatNumber(value, 2)
}
