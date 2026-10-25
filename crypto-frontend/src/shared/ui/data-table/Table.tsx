import type { ReactNode } from 'react'

interface Column<Row> {
  key: string
  header: ReactNode
  /** Numbers align right, so their digits line up (04 §3). */
  align?: 'start' | 'end'
  render: (row: Row) => ReactNode
  /** The column the rows are ordered by, and which way; set on a sortable column only. */
  sort?: 'ascending' | 'descending' | 'none' | undefined
}

export interface TableProps<Row> {
  /** Names the Table for assistive technology. */
  caption: string
  columns: readonly Column<Row>[]
  rows: readonly Row[]
  /** A stable business id for each row, never its index. */
  rowKey: (row: Row) => string
  /** The row whose details are open beside the Table. */
  selectedKey?: string | undefined
  empty?: ReactNode
}

/**
 * Plain tabular data for up to a few hundred rows: sticky header, rules between rows, row height from
 * the density preference (36px comfortable, 28px compact). Larger sets use the virtualised DataGrid.
 */
export function Table<Row>({ caption, columns, rows, rowKey, selectedKey, empty }: TableProps<Row>): React.JSX.Element {
  return (
    <div className="min-w-0 overflow-x-auto">
      <table className="w-full border-collapse text-sm">
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr>
            {columns.map((column) => (
              <th
                key={column.key}
                scope="col"
                aria-sort={column.sort}
                className={`sticky top-0 border-b border-rule bg-ink-1 px-3.5 py-2 text-xs font-medium whitespace-nowrap text-text-3 ${column.align === 'end' ? 'text-right' : 'text-left'}`}
              >
                {column.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 && empty !== undefined ? (
            <tr>
              <td colSpan={columns.length}>{empty}</td>
            </tr>
          ) : (
            rows.map((row) => {
              const key = rowKey(row)
              return (
                <tr
                  key={key}
                  aria-current={key === selectedKey ? 'true' : undefined}
                  className="border-b border-rule last:border-b-0 hover:bg-ink-2 aria-[current=true]:bg-brand/8"
                >
                  {columns.map((column) => (
                    <td
                      key={column.key}
                      className={`h-9 px-3.5 whitespace-nowrap compact:h-7 ${column.align === 'end' ? 'text-right tabular' : ''}`}
                    >
                      {column.render(row)}
                    </td>
                  ))}
                </tr>
              )
            })
          )}
        </tbody>
      </table>
    </div>
  )
}
