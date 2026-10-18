import { cva } from 'class-variance-authority'
import type { ReactNode } from 'react'

const noticeVariants = cva('flex items-start gap-2.5 rounded-control border px-3.5 py-2.5 text-sm text-text-2', {
  variants: {
    tone: {
      neutral: 'border-rule bg-ink-2',
      brand: 'border-brand/40 bg-brand/8',
      warning: 'border-warning-fg/40 bg-warning/8',
      critical: 'border-critical-fg/40 bg-critical/8',
    },
  },
  defaultVariants: { tone: 'neutral' },
})

export interface NoticeProps {
  tone?: 'neutral' | 'brand' | 'warning' | 'critical'
  /** A decorative icon at the start. */
  icon?: ReactNode
  /** The point, in bold, before the detail. */
  title?: string
  children: ReactNode
}

/** A sentence the user should read in place: a limitation, a degraded state, a suggestion. */
export function Notice({ tone, icon, title, children }: NoticeProps): React.JSX.Element {
  return (
    <div className={noticeVariants({ tone })}>
      {icon !== undefined && (
        <span aria-hidden="true" className="mt-0.5 flex shrink-0">
          {icon}
        </span>
      )}
      <p>
        {title !== undefined && <strong className="font-semibold text-text-1">{title}</strong>}
        {title !== undefined && '：'}
        {children}
      </p>
    </div>
  )
}
