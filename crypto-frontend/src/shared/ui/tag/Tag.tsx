import { cva } from 'class-variance-authority'
import type { ReactNode } from 'react'

/**
 * A short label with a meaning: a state, a source, a role. Semantic tones are solid fills of the mark
 * colour with its audited label colour (`on-*`, palette.json), so a state reads at a glance; colour is
 * never the only carrier, the words are.
 */
const tagVariants = cva(
  'inline-flex h-[22px] shrink-0 items-center gap-1.5 rounded-control px-2 text-xs font-semibold whitespace-nowrap',
  {
    variants: {
      tone: {
        neutral: 'bg-ink-2 text-text-2',
        brand: 'bg-accent text-on-accent',
        ok: 'bg-consensus text-on-consensus',
        warning: 'bg-warning text-on-warning',
        high: 'bg-high text-on-high',
        critical: 'bg-critical text-on-critical',
        quarantine: 'bg-quarantine text-on-quarantine',
        info: 'bg-ink-2 text-info-fg',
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
