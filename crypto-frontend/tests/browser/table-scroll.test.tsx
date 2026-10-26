import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

import '@/shared/styles/base.css'

// From its own module, not the barrel: modules this project loads but never draws would otherwise
// count as untested when its coverage is merged with the component tests'.
import { Table } from '@/shared/ui/data-table'

interface Row {
  id: string
}

const ROWS: Row[] = [{ id: 'r1' }, { id: 'r2' }]
const COLUMNS = Array.from({ length: 6 }, (_, index) => ({
  key: `c${String(index)}`,
  header: `第 ${String(index + 1)} 列`,
  render: (row: Row) => <span className="whitespace-nowrap">{`${row.id} 的一段较长的内容`}</span>,
}))

function TableIn({ width }: { width: number }): React.JSX.Element {
  return (
    <div style={{ width: `${String(width)}px` }}>
      <Table caption="成交记录" columns={COLUMNS} rows={ROWS} rowKey={(row) => row.id} />
    </div>
  )
}

afterEach(cleanup)

describe('a table that does not fit its place', () => {
  it('is a named region the keyboard can reach to scroll it sideways', async () => {
    render(<TableIn width={320} />)
    const region = await screen.findByRole('region', { name: '成交记录' })
    expect(region).toHaveAttribute('tabindex', '0')
    expect(region.scrollWidth).toBeGreaterThan(region.clientWidth)
  })

  it('adds no stop for the keyboard while it fits, and one once its place narrows', async () => {
    const { rerender } = render(<TableIn width={2000} />)
    await new Promise(requestAnimationFrame)
    expect(screen.queryByRole('region', { name: '成交记录' })).not.toBeInTheDocument()
    expect(document.querySelector('[tabindex]')).toBeNull()

    rerender(<TableIn width={320} />)
    expect(await screen.findByRole('region', { name: '成交记录' })).toHaveAttribute('tabindex', '0')
  })
})
