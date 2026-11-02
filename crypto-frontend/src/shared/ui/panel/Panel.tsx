import { useId, type ReactNode } from 'react'

import { PanelBoundary } from './PanelBoundary'

export interface PanelProps {
  title: string
  /** What the panel answers or how its figures are counted, after the title. */
  question?: string
  /** Controls and the freshness stamp, at the right of the header. */
  tools?: ReactNode
  /** The panel that answers the page's main question: a larger title (04 §4). */
  primary?: boolean
  /** `none` for content that runs to the edges, such as a Table. */
  padding?: 'normal' | 'none'
  children: ReactNode
}

/**
 * A titled region of a workspace. One per question; a page has one primary panel. A failure while
 * drawing its content stays inside it (the header remains, the body says what happened).
 */
export function Panel({
  title,
  question,
  tools,
  primary = false,
  padding = 'normal',
  children,
}: PanelProps): React.JSX.Element {
  const headingId = useId()
  return (
    <section aria-labelledby={headingId} className="flex min-w-0 flex-col rounded-panel bg-ink-1 shadow-panel">
      <header className="flex min-h-13 flex-wrap items-center gap-x-3 gap-y-1 px-5 pt-4 pb-2">
        <h2
          id={headingId}
          className={`leading-snug font-semibold text-text-1 ${primary ? 'text-lg tracking-tight' : 'text-md'}`}
        >
          {title}
        </h2>
        {question !== undefined && <span className="text-xs text-text-3">{question}</span>}
        {tools !== undefined && <div className="ml-auto flex items-center gap-2">{tools}</div>}
      </header>
      <div className={padding === 'none' ? 'min-w-0' : 'flex min-w-0 flex-col gap-4 px-5 py-4'}>
        <PanelBoundary title={title}>{children}</PanelBoundary>
      </div>
    </section>
  )
}
