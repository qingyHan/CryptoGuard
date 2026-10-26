import { act, render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

import { Table, WindowedList } from '@/shared/ui'

interface Fill {
  id: string
  price: number
}

const fills = (count: number): Fill[] =>
  Array.from({ length: count }, (_, index) => ({ id: `f${String(index)}`, price: 100 + index }))

const COLUMNS = [
  { key: 'id', header: '编号', render: (fill: Fill) => fill.id },
  { key: 'price', header: '成交价', align: 'end' as const, render: (fill: Fill) => String(fill.price) },
]

function scrollTo(y: number): void {
  act(() => {
    window.scrollY = y
    window.dispatchEvent(new Event('scroll'))
  })
}

afterEach(() => {
  window.scrollY = 0
})

describe('a long table', () => {
  it('draws every row up to a hundred, with no row positions', () => {
    render(<Table caption="成交记录" columns={COLUMNS} rows={fills(100)} rowKey={(fill) => fill.id} />)
    const table = screen.getByRole('table', { name: '成交记录' })
    expect(within(table).getAllByRole('row')).toHaveLength(101)
    expect(table).not.toHaveAttribute('aria-rowcount')
  })

  it('beyond a hundred draws only the rows near the viewport, each saying its place, and follows the scroll', () => {
    render(<Table caption="成交记录" columns={COLUMNS} rows={fills(10_000)} rowKey={(fill) => fill.id} />)
    const table = screen.getByRole('table', { name: '成交记录' })
    expect(table).toHaveAttribute('aria-rowcount', '10001')
    const drawn = (): HTMLElement[] =>
      within(table)
        .getAllByRole('row')
        .filter((row) => row.hasAttribute('data-key'))
    // 768 px of viewport at 36 px a row, and four rows either side.
    expect(drawn().length).toBeLessThan(60)
    expect(drawn()[0]).toHaveAttribute('aria-rowindex', '2')
    expect(drawn()[0]).toHaveTextContent('f0')

    scrollTo(36 * 5000)
    const now = drawn()
    expect(now.length).toBeLessThan(60)
    expect(now[0]).toHaveAttribute('aria-rowindex', String(5000 - 4 + 2))
    expect(within(table).getByText('f5000')).toBeInTheDocument()
    expect(within(table).queryByText('f0')).not.toBeInTheDocument()

    scrollTo(36 * 10_000)
    expect(within(table).getByText('f9999')).toBeInTheDocument()
  })

  it('keeps the page as tall as every row, with blank space above and below the drawn ones', () => {
    render(<Table caption="成交记录" columns={COLUMNS} rows={fills(1000)} rowKey={(fill) => fill.id} />)
    scrollTo(36 * 500)
    const spacers = within(screen.getByRole('table', { name: '成交记录' }))
      .getAllByRole('row', { hidden: true })
      .filter((row) => row.getAttribute('aria-hidden') === 'true')
    const heights = spacers.map((row) => Number.parseFloat(row.style.height))
    const drawn = within(screen.getByRole('table', { name: '成交记录' }))
      .getAllByRole('row')
      .filter((row) => row.hasAttribute('data-key')).length
    expect(heights[0]).toBe(36 * (500 - 4))
    expect((heights[0] ?? 0) + (heights[1] ?? 0) + drawn * 36).toBe(36 * 1000)
  })
})

describe('a long list', () => {
  it('beyond a hundred items draws those near the viewport, each with its place in the whole', () => {
    render(
      <WindowedList
        label="成交记录"
        items={fills(2000)}
        itemKey={(fill) => fill.id}
        render={(fill) => fill.id}
        estimate={76}
      />,
    )
    const list = screen.getByRole('list', { name: '成交记录' })
    const items = within(list).getAllByRole('listitem')
    expect(items.length).toBeLessThan(30)
    expect(items[0]).toHaveAttribute('aria-setsize', '2000')
    expect(items[0]).toHaveAttribute('aria-posinset', '1')

    scrollTo(76 * 1000)
    expect(within(list).getByText('f1000')).toBeInTheDocument()
  })

  it('draws a short list whole', () => {
    render(
      <WindowedList
        label="成交记录"
        items={fills(20)}
        itemKey={(fill) => fill.id}
        render={(fill) => fill.id}
        estimate={76}
      />,
    )
    expect(within(screen.getByRole('list', { name: '成交记录' })).getAllByRole('listitem')).toHaveLength(20)
  })
})
