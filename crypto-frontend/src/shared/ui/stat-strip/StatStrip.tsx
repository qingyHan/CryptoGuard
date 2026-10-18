import type { ReactNode } from 'react'

export interface Stat {
  label: string
  value: ReactNode
  /** One line of context under the value: the counting rule, a comparison. */
  note?: ReactNode
}

/** A row of the page's few headline figures, read left to right; wraps to two columns, then one. */
export function StatStrip({ stats }: { stats: readonly Stat[] }): React.JSX.Element {
  return (
    <dl className="grid overflow-hidden rounded-panel border border-rule bg-ink-1 sm:grid-cols-2 lg:grid-cols-4">
      {stats.map((stat) => (
        <div
          key={stat.label}
          className="flex min-w-0 flex-col gap-1.5 border-b border-rule px-[18px] py-3.5 last:border-b-0 sm:border-r sm:even:border-r-0 lg:border-b-0 lg:last:border-r-0 lg:even:border-r"
        >
          <dt className="text-xs text-text-2">{stat.label}</dt>
          <dd className="m-0 text-xl leading-tight font-semibold text-text-1 tabular">{stat.value}</dd>
          {stat.note !== undefined && <dd className="m-0 text-xs text-text-3">{stat.note}</dd>}
        </div>
      ))}
    </dl>
  )
}
