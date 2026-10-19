import { Tabs as BaseTabs } from '@base-ui/react/tabs'
import type { ReactNode } from 'react'

interface TabItem<T extends string> {
  value: T
  label: string
  /** A count shown after the label, such as the number of rows behind the tab. */
  count?: number
  content: ReactNode
}

export interface TabsProps<T extends string> {
  items: readonly TabItem<T>[]
  value: T
  onChange: (value: T) => void
}

/** Views of one subject in the same place; arrow keys move between tabs (WAI-ARIA tabs). */
export function Tabs<T extends string>({ items, value, onChange }: TabsProps<T>): React.JSX.Element {
  return (
    <BaseTabs.Root
      value={value}
      onValueChange={(next: T) => {
        onChange(next)
      }}
    >
      <BaseTabs.List className="flex gap-6 border-b border-rule px-5">
        {items.map((item) => (
          <BaseTabs.Tab
            key={item.value}
            value={item.value}
            className="inline-flex items-center gap-1.5 border-b-2 border-transparent py-3 text-sm text-text-2 transition-colors duration-150 ease-out hover:text-text-1 data-selected:border-brand data-selected:font-medium data-selected:text-text-1"
          >
            {item.label}
            {item.count !== undefined && <span className="text-xs text-text-3 tabular">{item.count}</span>}
          </BaseTabs.Tab>
        ))}
      </BaseTabs.List>
      {items.map((item) => (
        <BaseTabs.Panel key={item.value} value={item.value} className="outline-none">
          {item.content}
        </BaseTabs.Panel>
      ))}
    </BaseTabs.Root>
  )
}
