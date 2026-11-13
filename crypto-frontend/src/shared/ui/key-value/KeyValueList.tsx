import type { ReactNode } from 'react'

export interface KeyValue {
  key: string
  value: ReactNode
}

/** Facts about one thing, label beside value. */
export function KeyValueList({ items }: { items: readonly KeyValue[] }): React.JSX.Element {
  return (
    <dl className="grid grid-cols-[max-content_1fr] gap-x-5 gap-y-2.5 text-sm">
      {items.map((item) => (
        <div key={item.key} className="contents">
          <dt className="text-text-3">{item.key}</dt>
          <dd className="m-0 min-w-0 wrap-anywhere text-text-1">{item.value}</dd>
        </div>
      ))}
    </dl>
  )
}
