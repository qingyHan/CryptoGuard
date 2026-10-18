import type { ReactNode } from 'react'

import { Button } from '../button'

export interface EmptyStateProps {
  title: string
  /** What will appear here, or what to do next. */
  children?: ReactNode
  action?: ReactNode
}

/** Nothing to show yet, said plainly, with the next step (04 §10). */
export function EmptyState({ title, children, action }: EmptyStateProps): React.JSX.Element {
  return (
    <div className="flex flex-col items-center gap-2 px-5 py-10 text-center">
      <p className="font-medium text-text-1">{title}</p>
      {children !== undefined && <div className="max-w-md text-sm text-text-2">{children}</div>}
      {action !== undefined && <div className="mt-2">{action}</div>}
    </div>
  )
}

export interface ErrorStateProps {
  title: string
  /** What happened and what still holds (the session, the last data shown). */
  children?: ReactNode
  onRetry?: () => void
  retrying?: boolean
}

/** A failed load: what happened, and a retry when trying again can help. */
export function ErrorState({ title, children, onRetry, retrying = false }: ErrorStateProps): React.JSX.Element {
  return (
    <div role="alert" className="flex flex-col items-start gap-2 px-[18px] py-4">
      <p className="font-medium text-text-1">{title}</p>
      {children !== undefined && <div className="text-sm text-text-2">{children}</div>}
      {onRetry !== undefined && (
        <Button size="sm" disabled={retrying} onClick={onRetry}>
          {retrying ? '正在重试…' : '重试'}
        </Button>
      )}
    </div>
  )
}
