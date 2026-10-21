import type { ReactNode } from 'react'

export interface PageHeaderProps {
  /** The page's single heading. */
  title: string
  /** Page-level actions, aligned with the heading. */
  actions?: ReactNode
}

/** The page's heading and its actions on one line; no description under it. */
export function PageHeader({ title, actions }: PageHeaderProps): React.JSX.Element {
  return (
    <div className="flex flex-wrap items-center justify-between gap-4">
      <h1 className="text-xl font-bold tracking-tight text-text-1">{title}</h1>
      {actions !== undefined && <div className="flex max-w-full flex-wrap items-center gap-2">{actions}</div>}
    </div>
  )
}
