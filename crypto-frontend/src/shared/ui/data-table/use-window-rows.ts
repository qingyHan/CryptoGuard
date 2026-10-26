import { useCallback, useLayoutEffect, useState, useSyncExternalStore } from 'react'

export interface WindowRowsOptions {
  /** Every row's business key, in order: a measured height belongs to the row, wherever it moves. */
  keys: readonly string[]
  /** One row's height before it is measured. */
  estimate: number
  /** Rows drawn beyond the viewport on each side. */
  overscan: number
}

export interface WindowRange {
  /** The first and the last (exclusive) row to draw now. */
  start: number
  end: number
  /** Blank space above the first drawn row and below the last, in pixels. */
  before: number
  after: number
}

export interface WindowRowsHandles {
  /** Give to the element just above the first row: the list's place on the page. */
  anchor: (element: Element | null) => void
  /** Give to each drawn row's element, with its key in `data-key`, so its real height counts. */
  measure: (element: Element | null) => (() => void) | undefined
}

/** The offset of every row's top from the list's top, and the whole height, from the heights known. */
function offsetsOf(keys: readonly string[], estimate: number, heights: ReadonlyMap<string, number>): Float64Array {
  const offsets = new Float64Array(keys.length + 1)
  keys.forEach((key, index) => {
    offsets[index + 1] = (offsets[index] ?? 0) + (heights.get(key) ?? estimate)
  })
  return offsets
}

/** The last row whose top is at or above `y`. */
function rowAt(offsets: Float64Array, count: number, y: number): number {
  let low = 0
  let high = count - 1
  while (low < high) {
    const middle = Math.ceil((low + high) / 2)
    if ((offsets[middle] ?? 0) <= y) low = middle
    else high = middle - 1
  }
  return Math.max(0, low)
}

/**
 * The viewport, as last read in a scroll or resize event. Reading `scrollY` right after React has
 * changed the rows makes the browser lay the page out there and then, once for every commit; read in
 * the event, it costs nothing. While nothing listens it is read afresh.
 */
const viewport = { listeners: 0, top: 0, height: 0 }

function viewportNow(): { top: number; height: number } {
  return viewport.listeners > 0 ? viewport : { top: window.scrollY, height: window.innerHeight }
}

const subscribe = (onChange: () => void): (() => void) => {
  const read = (): void => {
    viewport.top = window.scrollY
    viewport.height = window.innerHeight
  }
  const changed = (): void => {
    read()
    onChange()
  }
  read()
  viewport.listeners += 1
  window.addEventListener('scroll', changed, { passive: true })
  window.addEventListener('resize', changed)
  return () => {
    viewport.listeners -= 1
    window.removeEventListener('scroll', changed)
    window.removeEventListener('resize', changed)
  }
}

/**
 * The rows of a long list that are near the viewport, as the page scrolls. Heights start as an
 * estimate and become what each drawn row measures; the page re-renders only when the range of rows to
 * draw changes, not on every scroll event.
 */
export function useWindowRows({ keys, estimate, overscan }: WindowRowsOptions): [WindowRange, WindowRowsHandles] {
  const count = keys.length
  const [anchor, setAnchor] = useState<Element | null>(null)
  // Where the list starts on the page; anything above it growing or shrinking moves it.
  const [top, setTop] = useState(0)
  useLayoutEffect(() => {
    if (anchor === null) return undefined
    const place = (): void => {
      setTop(anchor.getBoundingClientRect().top + window.scrollY)
    }
    place()
    const observer = new ResizeObserver(place)
    observer.observe(document.body)
    return () => {
      observer.disconnect()
    }
  }, [anchor])

  // Measured heights, by row key; a new map whenever one changes, so the offsets follow. The offsets
  // are worked out again only when the keys (the rows, or their order) or a height change, not as the
  // page scrolls.
  const [heights, setHeights] = useState<ReadonlyMap<string, number>>(() => new Map())
  const offsets = offsetsOf(keys, estimate, heights)

  // The range as text, so scrolling within it does not re-render.
  const range = useSyncExternalStore(subscribe, () => {
    const { top: scrolled, height } = viewportNow()
    const from = scrolled - top
    const first = rowAt(offsets, count, from)
    const last = rowAt(offsets, count, from + height)
    return `${String(Math.max(0, first - overscan))}:${String(Math.min(count, last + 1 + overscan))}`
  })
  const [start = 0, end = 0] = range.split(':').map(Number)

  // One observer for every drawn row, made with the hook (a row's ref is attached before this
  // component's effects run): a row that changes height (a wrapped cell, the density) is remeasured.
  const [observer] = useState(
    () =>
      new ResizeObserver((entries) => {
        const measured = entries.flatMap((entry) => {
          const key = entry.target instanceof HTMLElement ? entry.target.dataset['key'] : undefined
          const height = entry.target.getBoundingClientRect().height
          return key === undefined || height <= 0 ? [] : [{ key, height }]
        })
        setHeights((current) => {
          // A row not measured before counts as the estimate already: measuring it at the estimate
          // changes no offset, so it makes no new map and no render.
          const changed = measured.filter(({ key, height }) => (current.get(key) ?? estimate) !== height)
          if (changed.length === 0) return current
          const next = new Map(current)
          for (const { key, height } of changed) next.set(key, height)
          return next
        })
      }),
  )
  useLayoutEffect(
    () => () => {
      observer.disconnect()
    },
    [observer],
  )
  // A ref with a cleanup: a row that scrolls out of the window stops being watched.
  const measure = useCallback(
    (element: Element | null) => {
      if (element === null) return undefined
      observer.observe(element)
      return () => {
        observer.unobserve(element)
      }
    },
    [observer],
  )

  const total = offsets[count] ?? 0
  return [
    {
      start,
      end,
      before: offsets[start] ?? 0,
      after: Math.max(0, total - (offsets[end] ?? total)),
    },
    { anchor: setAnchor, measure },
  ]
}
