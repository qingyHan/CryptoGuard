import { cva } from 'class-variance-authority'
import type { ReactNode } from 'react'

/**
 * A short label with a meaning: a state, a source, a role. Semantic tones are a soft tint of the mark
 * colour with its audited text tone (`*-fg` on `badge-alpha`, palette.json), so a page of states stays
 * calm; only critical is a solid fill, the one thing on a page meant to stop the eye. Colour is never the
 * only carrier, the words are.
 */
const tagVariants = cva(
  'inline-flex h-[22px] shrink-0 items-center gap-1.5 rounded-control px-2 text-xs font-medium whitespace-nowrap',
  {
    variants: {
      tone: {
        neutral: 'bg-ink-2 text-text-2',
        brand: 'bg-tint-brand text-brand',
        ok: 'bg-tint-consensus text-consensus-fg',
        warning: 'bg-tint-warning text-warning-fg',
        high: 'bg-tint-high text-high-fg',
        critical: 'bg-critical text-on-critical',
        quarantine: 'bg-tint-quarantine text-quarantine-fg',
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
