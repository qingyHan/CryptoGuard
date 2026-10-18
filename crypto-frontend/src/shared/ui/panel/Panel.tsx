import { useId, type ReactNode } from 'react'

export interface PanelProps {
  title: string
  /** What the panel answers or how its figures are counted, after the title. */
  question?: string
  /** Controls and the freshness stamp, at the right of the header. */
  tools?: ReactNode
  /** The panel that answers the page's main question: a stronger edge (04 §4). */
  primary?: boolean
  /** `none` for content that runs to the edges, such as a Table. */
  padding?: 'normal' | 'none'
  children: ReactNode
}

/** A titled region of a workspace. One per question; a page has one primary panel. */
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
    <section
      aria-labelledby={headingId}
      className={`flex min-w-0 flex-col rounded-panel border bg-ink-1 ${primary ? 'border-rule-strong/50' : 'border-rule'}`}
    >
      <header className="flex min-h-[52px] flex-wrap items-center gap-x-2.5 gap-y-1 border-b border-rule px-[18px] py-3">
        <h2 id={headingId} className="text-md leading-snug font-semibold text-text-1">
          {title}
        </h2>
        {question !== undefined && <span className="text-xs text-text-3">{question}</span>}
        {tools !== undefined && <div className="ml-auto flex items-center gap-2">{tools}</div>}
      </header>
      <div className={padding === 'none' ? 'min-w-0' : 'flex min-w-0 flex-col gap-3.5 px-[18px] py-4'}>{children}</div>
    </section>
  )
}
