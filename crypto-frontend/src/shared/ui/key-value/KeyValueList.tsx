import type { ReactNode } from 'react'

export interface KeyValue {
  key: string
  value: ReactNode
}

/** Facts about one thing, side by side in a narrow pane or grouped across a wide panel. */
export function KeyValueList({
  items,
  layout = 'rows',
}: {
  items: readonly KeyValue[]
  layout?: 'rows' | 'columns'
}): React.JSX.Element {
  const columns = layout === 'columns'
  return (
    <dl
      className={`grid gap-x-5 gap-y-2.5 text-sm ${columns ? 'grid-cols-[repeat(auto-fit,minmax(min(100%,12rem),1fr))]' : 'grid-cols-[max-content_1fr]'}`}
    >
      {items.map((item) => (
        <div key={item.key} className={columns ? 'flex min-w-0 flex-col gap-0.5' : 'contents'}>
          <dt className="text-text-3">{item.key}</dt>
          <dd className="m-0 min-w-0 wrap-anywhere text-text-1">{item.value}</dd>
        </div>
      ))}
    </dl>
  )
}
