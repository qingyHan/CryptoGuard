import { cva } from 'class-variance-authority'
import type { ReactNode } from 'react'

/**
 * A short label with a meaning: a state, a source, a role. Semantic tones use the text tier on a
 * 12% tint of the graphic tier, the badge treatment audited in palette.json (04 §2.2); colour is never
 * the only carrier, the words are.
 */
const tagVariants = cva(
  'inline-flex h-[22px] shrink-0 items-center gap-1.5 rounded-cell border px-2 text-xs font-medium whitespace-nowrap',
  {
    variants: {
      tone: {
        neutral: 'border-rule bg-ink-2 text-text-2',
        brand: 'border-brand/30 bg-brand/12 text-brand',
        ok: 'border-consensus-fg/25 bg-consensus/12 text-consensus-fg',
        warning: 'border-warning-fg/25 bg-warning/12 text-warning-fg',
        high: 'border-high-fg/25 bg-high/12 text-high-fg',
        critical: 'border-critical-fg/30 bg-critical/12 text-critical-fg',
        quarantine: 'border-quarantine-fg/30 bg-quarantine/12 text-quarantine-fg',
        info: 'border-rule bg-ink-2 text-info-fg',
      },
    },
    defaultVariants: { tone: 'neutral' },
  },
)

type TagTone = 'neutral' | 'brand' | 'ok' | 'warning' | 'high' | 'critical' | 'quarantine' | 'info'

export interface TagProps {
  tone?: TagTone
  /** A leading dot in the tag's colour, for live states such as 「实时订阅」. */
  dot?: boolean
  children: ReactNode
}

export function Tag({ tone, dot = false, children }: TagProps): React.JSX.Element {
  return (
    <span className={tagVariants({ tone })}>
      {dot && <span aria-hidden="true" className="size-1.5 rounded-full bg-current" />}
      {children}
    </span>
  )
}
