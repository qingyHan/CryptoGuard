import type { HealthTone } from '@/domains/monitor'

/** Text, solid fill and soft fill for each tone; unknown is neutral, never green. */
export const TONE_CLASS: Readonly<Record<HealthTone, { text: string; fill: string; soft: string }>> = {
  ok: { text: 'text-consensus-fg', fill: 'bg-consensus', soft: 'bg-consensus/12' },
  warning: { text: 'text-warning-fg', fill: 'bg-warning', soft: 'bg-warning/15' },
  critical: { text: 'text-critical-fg', fill: 'bg-critical', soft: 'bg-critical/12' },
  unknown: { text: 'text-text-3', fill: 'bg-text-3', soft: 'bg-ink-2' },
}
