/** How the page writes a node's figures and states; an unknown figure is said as such. */
import type { StatusTone } from '@/domains/lineage'
import { formatAge, formatNumber } from '@/shared/lib/format'

export const throughputText = (perSecond: number | undefined): string | undefined =>
  perSecond === undefined ? undefined : `${formatNumber(perSecond, perSecond < 10 ? 2 : 1)} 条/秒`

export function lagText(seconds: number | undefined): string | undefined {
  if (seconds === undefined) return undefined
  if (seconds < 60) return `滞后 ${formatNumber(seconds, 0)} 秒`
  if (seconds < 3600) return `滞后 ${formatNumber(seconds / 60, 0)} 分钟`
  return `滞后 ${formatNumber(seconds / 3600, 1)} 小时`
}

/** 「3 分钟前」, or 「最近活动未知」. */
export const seenText = (at: number | undefined, now: number): string =>
  at === undefined ? '最近活动未知' : `最近活动 ${formatAge(at, now)}`

/** The tag tone of each state. */
export const TAG_TONE: Readonly<Record<StatusTone, 'ok' | 'neutral' | 'warning' | 'high' | 'critical' | 'info'>> = {
  ok: 'ok',
  idle: 'neutral',
  warning: 'warning',
  high: 'high',
  critical: 'critical',
  unknown: 'info',
}

/** The line colour of each state, for links and the edge of a node. */
export const LINE_TONE: Readonly<Record<StatusTone, { stroke: string; fill: string; border: string }>> = {
  ok: { stroke: 'stroke-consensus-fg', fill: 'fill-consensus-fg', border: 'border-consensus-fg' },
  idle: { stroke: 'stroke-text-3', fill: 'fill-text-3', border: 'border-rule-strong' },
  warning: { stroke: 'stroke-warning-fg', fill: 'fill-warning-fg', border: 'border-warning-fg' },
  high: { stroke: 'stroke-high-fg', fill: 'fill-high-fg', border: 'border-high-fg' },
  critical: { stroke: 'stroke-critical-fg', fill: 'fill-critical-fg', border: 'border-critical-fg' },
  unknown: { stroke: 'stroke-text-2', fill: 'fill-text-2', border: 'border-text-2' },
}
