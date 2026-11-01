/** How the page writes its figures; an unknown figure is said as such, never as zero. */
import { bytesText } from '@/domains/storage'

/** A share 0–1 as a percentage with two decimals; unknown → 「未采集」. */
export const percentText = (share: number | undefined): string =>
  share === undefined ? '未采集' : `${(share * 100).toFixed(2)}%`

/** `101 GB / 1007 GB`; only the used figure when the capacity is not known. */
export const usageText = (used: number | undefined, total: number | undefined): string =>
  total === undefined || total === 0 ? bytesText(used) : `${bytesText(used)} / ${bytesText(total)}`

const TIME = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

export const timeText = (at: number | undefined): string => (at === undefined ? '—' : TIME.format(at))

const DATE = new Intl.DateTimeFormat('zh-CN', { year: 'numeric', month: '2-digit', day: '2-digit' })

export const dateText = (at: number): string => DATE.format(at)
