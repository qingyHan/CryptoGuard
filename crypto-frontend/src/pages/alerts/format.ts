/** How the alerts workspace writes its readings: one place, so the list and the detail agree. */
import { priceDigits } from '@/domains/alerts'
import { formatNumber, formatSigned } from '@/shared/lib/format'

/** A moment as the reader's local time, to the second. */
export const localTime = (at: number): string => new Date(at).toLocaleString('zh-CN', { hour12: false })

/** The same moment in UTC, for the tooltip: what the backend and the logs say. */
export const utcTime = (at: number): string => `${new Date(at).toISOString().slice(0, 19).replace('T', ' ')} UTC`

/** A price with as many digits as its size needs; unknown stays unknown. */
export const priceText = (price: number | undefined): string =>
  price === undefined ? '—' : formatNumber(price, priceDigits(price))

/** A change in percent, signed; zero is neutral, unknown is a dash. */
export const changeText = (percent: number | undefined): string =>
  percent === undefined ? '—' : `${formatSigned(percent, 2)}%`
