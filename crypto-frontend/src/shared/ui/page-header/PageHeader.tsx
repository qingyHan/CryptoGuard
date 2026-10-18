import type { ReactNode } from 'react'

export interface PageHeaderProps {
  /** The page's single heading. */
  title: string
  /** The question this page answers, in the user's words (04 §3). */
  question: string
  /** Page-level actions, aligned with the heading. */
  actions?: ReactNode
}

export function PageHeader({ title, question, actions }: PageHeaderProps): React.JSX.Element {
  return (
    <div className="flex flex-wrap items-end justify-between gap-4">
      <div className="flex flex-col gap-1">
        <h1 className="text-xl font-semibold text-text-1">{title}</h1>
        <p className="text-text-2">{question}</p>
      </div>
      {actions !== undefined && <div className="flex items-center gap-2">{actions}</div>}
    </div>
  )
}
