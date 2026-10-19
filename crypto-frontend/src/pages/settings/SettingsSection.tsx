import type { ReactNode } from 'react'

export interface SettingsSectionProps {
  id: string
  title: string
  /** A small mark before the title. */
  icon: ReactNode
  /** Actions and freshness, at the right of the title. */
  tools?: ReactNode
  children: ReactNode
}

/** One area of settings, reachable from the index at the side by its id. */
export function SettingsSection({ id, title, icon, tools, children }: SettingsSectionProps): React.JSX.Element {
  const headingId = `${id}-heading`
  return (
    <section id={id} aria-labelledby={headingId} className="flex scroll-mt-32 flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3">
        <span className="grid size-9 place-items-center rounded-control bg-brand/10 text-brand">{icon}</span>
        <h2 id={headingId} className="text-lg font-bold tracking-tight text-text-1">
          {title}
        </h2>
        {tools !== undefined && <div className="ml-auto flex items-center gap-3">{tools}</div>}
      </div>
      {children}
    </section>
  )
}

/** When a reading was taken, as a local time with seconds. */
export function ReadAt({ at }: { at: number }): React.JSX.Element {
  const moment = new Date(at)
  return (
    <span className="text-xs text-text-3">
      读取于{' '}
      <time dateTime={moment.toISOString()} className="tabular">
        {moment.toLocaleTimeString('zh-CN', { hour12: false })}
      </time>
    </span>
  )
}
