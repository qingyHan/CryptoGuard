/** How the pair configuration page writes its figures; an unknown one is said as such, never as zero. */
import type { SymbolConfig } from '@/domains/symbols'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

export const timeText = (at: number | undefined): string => (at === undefined ? '—' : TIME.format(at))

/** A price with the row's own precision; without one, as stored. */
function priceText(value: number, precision: number | undefined): string {
  return precision === undefined
    ? String(value)
    : value.toLocaleString('en-US', { minimumFractionDigits: precision, maximumFractionDigits: precision })
}

/** `100.00 – 1,000.00`, `≥ 100.00`, `≤ 1,000.00`, or 「不限」. */
export function priceRangeText(config: SymbolConfig): string {
  const { minPrice, maxPrice, pricePrecision } = config
  if (minPrice === undefined && maxPrice === undefined) return '不限'
  if (maxPrice === undefined && minPrice !== undefined) return `≥ ${priceText(minPrice, pricePrecision)}`
  if (minPrice === undefined && maxPrice !== undefined) return `≤ ${priceText(maxPrice, pricePrecision)}`
  return `${priceText(minPrice ?? 0, pricePrecision)} – ${priceText(maxPrice ?? 0, pricePrecision)}`
}
