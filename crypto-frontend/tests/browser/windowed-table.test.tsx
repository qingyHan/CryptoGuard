import { cleanup, render } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

import '@/shared/styles/base.css'

// From its own module, not the barrel: modules this project loads but never draws would otherwise
// count as untested when its coverage is merged with the component tests'.
import { Table } from '@/shared/ui/data-table'

interface Row {
  id: string
  /** The row's height in twenty-pixel steps: rows are not all the same height. */
  lines: number
}

const ROWS: Row[] = Array.from({ length: 2000 }, (_, index) => ({ id: `r${String(index)}`, lines: 1 + (index % 3) }))

const COLUMNS = [
  { key: 'id', header: '编号', render: (row: Row) => row.id },
  {
    key: 'text',
    header: '内容',
    // A block of a fixed height per row, sized inline so the rows cannot all come out one height.
    render: (row: Row) => <span style={{ display: 'block', height: `${String(row.lines * 20)}px` }}>{row.id}</span>,
  },
]

/** The drawn rows, top to bottom, with where they sit on the page. */
function drawnRows(): { index: number; top: number; bottom: number }[] {
  return [...document.querySelectorAll<HTMLTableRowElement>('tbody tr[data-key]')].map((row) => {
    const box = row.getBoundingClientRect()
    // The header row is row 1.
    const index = Number(row.getAttribute('aria-rowindex')) - 2
    return { index, top: box.top + window.scrollY, bottom: box.bottom + window.scrollY }
  })
}

const frames = (count: number): Promise<void> =>
  new Promise((resolve) => {
    const step = (left: number): void => {
      if (left === 0) resolve()
      else
        requestAnimationFrame(() => {
          step(left - 1)
        })
    }
    step(count)
  })

/** Scrolls to each of `ys` in turn, waits `wait` frames there, and then calls `there`. */
const scrollThrough = (ys: readonly number[], wait: number, there: () => void = () => undefined): Promise<void> =>
  ys.reduce<Promise<void>>(async (previous, y) => {
    await previous
    window.scrollTo(0, y)
    await frames(wait)
    there()
  }, Promise.resolve())

/** `from`, `from + step`, … below `to`. */
const steps = (from: number, to: number, step: number): number[] =>
  Array.from({ length: Math.ceil((to - from) / step) }, (_, index) => from + index * step)

afterEach(() => {
  cleanup()
  window.scrollTo(0, 0)
})

describe('a long table in a real browser', () => {
  it('lays the drawn rows end to end at their measured heights, wherever the page is scrolled', async () => {
    render(<Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />)
    await frames(3)
    await scrollThrough([0, 20_000, 45_000], 4, () => {
      const rows = drawnRows()
      expect(rows.length).toBeGreaterThan(10)
      expect(rows.length).toBeLessThan(80)
      // Consecutive indexes, each row starting where the one before ends: no gap, no overlap.
      rows.slice(1).forEach((row, offset) => {
        const before = rows[offset]
        expect(row.index).toBe((before?.index ?? 0) + 1)
        expect(Math.abs(row.top - (before?.bottom ?? 0))).toBeLessThanOrEqual(1)
      })
      // The viewport is covered by drawn rows from its top (or from the table's first row, which may sit
      // lower) to its bottom.
      const first = rows[0]
      const uncovered = first?.index === 0 ? 0 : Math.max(0, (first?.top ?? 0) - window.scrollY)
      expect(uncovered).toBeLessThanOrEqual(1)
      expect(rows.at(-1)?.bottom).toBeGreaterThanOrEqual(window.scrollY + window.innerHeight - 1)
    })
  })

  it('really draws rows of different heights', async () => {
    render(<Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />)
    await frames(3)
    expect(new Set(drawnRows().map((row) => Math.round(row.bottom - row.top))).size).toBe(3)
  })

  it('does not let the browser move the page to keep a drawn row in place', () => {
    render(<Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />)
    const table = document.querySelector('table')
    expect(table === null ? undefined : getComputedStyle(table).overflowAnchor).toBe('none')
  })

  it('keeps each row’s measured height with the row when the rows come in another order', async () => {
    const { rerender } = render(<Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />)
    // Draw, and so measure, every row on the way down, a viewport at a time.
    const height = new Map<number, number>()
    await scrollThrough(steps(0, 90_000, window.innerHeight), 2, () => {
      // What a row of each height class really measures (the row's own minimum height included).
      for (const row of drawnRows()) height.set(ROWS[row.index]?.lines ?? 0, row.bottom - row.top)
    })
    // Short rows first: a height kept by position rather than by row would now put the rows above the
    // window at the wrong total height, and the drawn rows at the wrong place.
    const sorted = ROWS.toSorted((a, b) => a.lines - b.lines)
    rerender(<Table caption="长表" columns={COLUMNS} rows={sorted} rowKey={(row) => row.id} />)
    window.scrollTo(0, 30_000)
    await frames(2)
    const rows = drawnRows()
    const first = rows[0]
    const spacer = document.querySelector('tbody tr')?.getBoundingClientRect().top ?? 0
    const above = sorted.slice(0, first?.index).reduce((sum, row) => sum + (height.get(row.lines) ?? 0), 0)
    // Layout works in 1/64 px units, so each row above may differ from its measured height by one of
    // them; heights kept by position instead are off by thousands of pixels here.
    expect(Math.abs((first?.top ?? 0) - (spacer + window.scrollY + above))).toBeLessThanOrEqual(
      1 + (first?.index ?? 0) / 64,
    )
    expect(first?.top).toBeLessThanOrEqual(window.scrollY + 1)
    expect(rows.at(-1)?.bottom).toBeGreaterThanOrEqual(window.scrollY + window.innerHeight - 1)
  })

  it('reaches the last row at the bottom of the page, the page as tall as every row measured', async () => {
    render(<Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />)
    // Scroll down in steps so rows get measured on the way, then to the very end.
    await scrollThrough(steps(0, 200_000, 4_000), 2)
    window.scrollTo(0, document.documentElement.scrollHeight)
    await frames(4)
    window.scrollTo(0, document.documentElement.scrollHeight)
    await frames(4)
    const rows = drawnRows()
    expect(rows.at(-1)?.index).toBe(ROWS.length - 1)
    const table = document.querySelector('table')?.getBoundingClientRect()
    expect(Math.abs((rows.at(-1)?.bottom ?? 0) - ((table?.bottom ?? 0) + window.scrollY))).toBeLessThanOrEqual(1)
  })
})

/** The header cells' widths, in whole pixels. */
const widthsOf = (): number[] =>
  [...document.querySelectorAll<HTMLTableCellElement>('thead th')].map((cell) =>
    Math.round(cell.getBoundingClientRect().width),
  )

describe('a long table’s columns', () => {
  it('keeps the widths its first rows gave its columns, as fixed widths, while it scrolls', async () => {
    const short = ROWS.slice(0, 100)
    // The same columns laid out by their content, as a table of a hundred rows is.
    const { unmount } = render(<Table caption="短表" columns={COLUMNS} rows={short} rowKey={(row) => row.id} />)
    await frames(2)
    const natural = widthsOf()
    unmount()

    render(<Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />)
    await frames(3)
    const table = document.querySelector('table')
    expect(table === null ? undefined : getComputedStyle(table).tableLayout).toBe('fixed')
    expect(widthsOf()).toEqual(natural)
    await scrollThrough([20_000, 45_000], 3)
    expect(widthsOf()).toEqual(natural)
  })

  it('measures them again when its place changes width', async () => {
    const { rerender } = render(
      <div style={{ width: '900px' }}>
        <Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />
      </div>,
    )
    await frames(3)
    const wide = widthsOf()
    rerender(
      <div style={{ width: '500px' }}>
        <Table caption="长表" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />
      </div>,
    )
    await frames(4)
    const narrow = widthsOf()
    expect(narrow.reduce((sum, width) => sum + width, 0)).toBeLessThanOrEqual(500)
    expect(narrow).not.toEqual(wide)
    expect(getComputedStyle(document.querySelector('table') ?? document.body).tableLayout).toBe('fixed')
  })
})
