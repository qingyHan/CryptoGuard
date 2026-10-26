import type { ReactNode } from 'react'

import { useWindowRows } from './use-window-rows'

/** From this many items only those near the viewport are drawn, as for tables. */
const WINDOW_FROM = 100
const OVERSCAN = 8

export interface WindowedListProps<Item> {
  /** Names the list for assistive technology. */
  label: string
  items: readonly Item[]
  /** A stable business id for each item, never its index. */
  itemKey: (item: Item) => string
  /** The item's content; the list draws the `li` around it. */
  render: (item: Item) => ReactNode
  /** An estimate of one item's height, corrected as items are drawn. */
  estimate: number
  className?: string | undefined
  itemClassName?: string | undefined
}

function Windowed<Item>({
  label,
  items,
  itemKey,
  render,
  estimate,
  className = '',
  itemClassName = '',
}: WindowedListProps<Item>): React.JSX.Element {
  const [range, { anchor, measure }] = useWindowRows({
    keys: items.map(itemKey),
    estimate,
    overscan: OVERSCAN,
  })
  return (
    // The blank space above and below the drawn items is the list's own padding, so dividers between
    // items see no extra children. The page is not moved to keep a drawn item in place (see Table).
    <ul
      ref={anchor}
      aria-label={label}
      className={`[overflow-anchor:none] ${className}`}
      style={{ paddingTop: `${String(range.before)}px`, paddingBottom: `${String(range.after)}px` }}
    >
      {items.slice(range.start, range.end).map((item, offset) => (
        <li
          key={itemKey(item)}
          ref={measure}
          data-key={itemKey(item)}
          aria-setsize={items.length}
          aria-posinset={range.start + offset + 1}
          className={itemClassName}
        >
          {render(item)}
        </li>
      ))}
    </ul>
  )
}

/**
 * A list of like items (the cards of a narrow screen). Beyond a hundred items only those near the
 * viewport are drawn; each drawn item says its place in the whole.
 */
export function WindowedList<Item>(props: WindowedListProps<Item>): React.JSX.Element {
  if (props.items.length > WINDOW_FROM) return <Windowed {...props} />
  const { label, items, itemKey, render, className = '', itemClassName = '' } = props
  return (
    <ul aria-label={label} className={className}>
      {items.map((item) => (
        <li key={itemKey(item)} className={itemClassName}>
          {render(item)}
        </li>
      ))}
    </ul>
  )
}
