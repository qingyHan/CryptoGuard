import type { StageHealth } from '@/domains/monitor'

import type { CriterionTone } from './verdict'

/** Text, solid fill and soft fill for each tone; unknown is neutral, never green. */
export const TONE_CLASS: Readonly<Record<CriterionTone, { text: string; fill: string; soft: string }>> = {
  ok: { text: 'text-consensus-fg', fill: 'bg-consensus', soft: 'bg-consensus/12' },
  warning: { text: 'text-warning-fg', fill: 'bg-warning', soft: 'bg-warning/15' },
  critical: { text: 'text-critical-fg', fill: 'bg-critical', soft: 'bg-critical/12' },
  unknown: { text: 'text-text-3', fill: 'bg-text-3', soft: 'bg-ink-2' },
}

export const STAGE_TONE: Readonly<Record<StageHealth, CriterionTone>> = {
  ok: 'ok',
  starting: 'warning',
  degraded: 'warning',
  failed: 'critical',
  unknown: 'unknown',
}

export const STAGE_TEXT: Readonly<Record<StageHealth, string>> = {
  ok: '运行中',
  starting: '启动中',
  degraded: '降级',
  failed: '故障',
  unknown: '状态未知',
}
