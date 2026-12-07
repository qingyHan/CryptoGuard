import { useCallback, type ReactNode } from 'react'

import { useFrozenColumns } from './use-frozen-columns'
import { useScrollsSideways } from './use-scrolls-sideways'
import { useWindowRows } from './use-window-rows'

interface Column<Row> {
  key: string
  header: ReactNode
  /** Numbers align right, so their digits line up (04 §3). */
  align?: 'start' | 'end'
  render: (row: Row) => ReactNode
  /** The column the rows are ordered by, and which way; set on a sortable column only. */
  sort?: 'ascending' | 'descending' | 'none' | undefined
  /** An explicit width for a fixed column layout. Leave the fill column without a width. */
  width?: string
  /**
   * The one column that takes the width the others leave, its text cut with an ellipsis: a long message
   * no longer pushes the table wider than its place.
   */
  fill?: boolean
  /**
   * Below this width of the table's place (a container width, whatever the screen or the sidebar), the
   * column is left out: a detail that can wait for the row's own view. 3xl 768, 4xl 896, 5xl 1024, 6xl 1152px.
   */
  hideBelow?: '3xl' | '4xl' | '5xl' | '6xl' | undefined
}

/** Written out whole, so the stylesheet generator finds every class. */
const HIDDEN_BELOW = {
  '3xl': 'hidden @3xl:table-cell',
  '4xl': 'hidden @4xl:table-cell',
  '5xl': 'hidden @5xl:table-cell',
  '6xl': 'hidden @6xl:table-cell',
} as const

/** The classes a column's header and cells share: where it is left out, and whether it fills. */
const columnClass = (column: Column<never>, fixed = false): string =>
  [
    column.hideBelow === undefined ? '' : HIDDEN_BELOW[column.hideBelow],
    column.fill === true ? `${fixed ? '' : 'w-full'} max-w-0 overflow-hidden text-ellipsis` : '',
  ].join(' ')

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

/** From this many rows only those near the viewport are drawn (02 §8). */
const VIRTUAL_FROM = 100
/** A comfortable row; rows are measured as they are drawn, so the compact density corrects itself. */
const ROW_ESTIMATE = 36
/**
 * Rows drawn beyond the viewport on each side. The rows follow the scroll before the frame is painted,
 * so a few suffice; each one more is drawn and laid out again on every frame of a fast scroll (twelve
 * made one frame in seven miss).
 */
const OVERSCAN = 4

interface RowsProps<Row> {
  columns: readonly Column<Row>[]
  rows: readonly Row[]
  rowKey: (row: Row) => string
  selectedKey: string | undefined
}

const ROW_LOOK = 'border-b border-rule last:border-b-0 hover:bg-ink-2 aria-[current=true]:bg-brand/8'

function Cells<Row>({ columns, row }: { columns: readonly Column<Row>[]; row: Row }): React.JSX.Element {
  return (
    <>
      {columns.map((column) => (
        <td
          key={column.key}
          className={`h-9 px-3.5 whitespace-nowrap compact:h-7 ${column.align === 'end' ? 'text-right tabular' : ''} ${columnClass(column)}`}
        >
          {column.render(row)}
        </td>
      ))}
    </>
  )
}

function AllRows<Row>({ columns, rows, rowKey, selectedKey }: RowsProps<Row>): React.JSX.Element {
  return (
    <>
      {rows.map((row) => {
        const key = rowKey(row)
        return (
          <tr key={key} aria-current={key === selectedKey ? 'true' : undefined} className={ROW_LOOK}>
            <Cells columns={columns} row={row} />
          </tr>
        )
      })}
    </>
  )
}

/**
 * The rows of a long table, drawn only near the viewport as the page scrolls. Spacer rows keep the
 * table's height, so the page scrolls as if every row were there; each drawn row says its place
 * (`aria-rowindex`), and the table says how many there are.
 */
function WindowedRows<Row>({ columns, rows, rowKey, selectedKey }: RowsProps<Row>): React.JSX.Element {
  const [range, { anchor, measure }] = useWindowRows({
    keys: rows.map(rowKey),
    estimate: ROW_ESTIMATE,
    overscan: OVERSCAN,
  })
  return (
    <>
      <tr ref={anchor} aria-hidden="true" style={{ height: `${String(range.before)}px` }} />
      {rows.slice(range.start, range.end).map((row, offset) => {
        const index = range.start + offset
        const key = rowKey(row)
        return (
          <tr
            key={key}
            ref={measure}
            data-key={key}
            aria-rowindex={index + 2}
            aria-current={key === selectedKey ? 'true' : undefined}
            className={ROW_LOOK}
          >
            <Cells columns={columns} row={row} />
          </tr>
        )
      })}
      <tr aria-hidden="true" style={{ height: `${String(range.after)}px` }} />
    </>
  )
}

/**
 * Tabular data: sticky header, rules between rows, row height from the density preference (36px
 * comfortable, 28px compact). Beyond a hundred rows only the rows near the viewport are drawn, so ten
 * thousand scroll as smoothly as ten. A table too wide for its place scrolls sideways and takes the
 * keyboard focus to do so.
 */
export function Table<Row>({ caption, columns, rows, rowKey, selectedKey, empty }: TableProps<Row>): React.JSX.Element {
  const windowed = rows.length > VIRTUAL_FROM
  const fixed = columns.some((column) => column.width !== undefined)
  // A table wider than its place scrolls sideways; the keyboard can then reach it to scroll it, and it
  // is named as the region it is.
  const [scroller, sideways] = useScrollsSideways()
  // A long table holds its column widths once measured (see useFrozenColumns).
  const [header, place, widths] = useFrozenColumns(windowed && !fixed, columns.map((column) => column.key).join('|'))
  const box = useCallback(
    (element: HTMLElement | null) => {
      scroller(element)
      place(element)
    },
    [scroller, place],
  )
  return (
    <div
      ref={box}
      // A long table's rows change on every frame of a scroll: the page around it is not laid out again.
      // A container, so columns can leave by the width the table actually has.
      className={`@container min-w-0 overflow-x-auto ${windowed ? '[contain:content]' : ''}`}
      {...(sideways ? { tabIndex: 0, role: 'region', 'aria-label': caption } : {})}
    >
      <table
        // Drawn rows come and go and change the spacers' heights: the browser must not move the page to
        // keep one of them in place, or that move changes which rows to draw, and so on without end.
        // With its widths held, a cell wider than its column ends in an ellipsis instead of pushing it.
        className={`border-collapse text-sm ${windowed ? '[overflow-anchor:none]' : ''} ${widths === undefined ? 'w-full' : 'min-w-full'} ${fixed || widths !== undefined ? 'table-fixed [&_td]:overflow-hidden [&_td]:text-ellipsis' : ''}`}
        style={{
          width: widths === undefined ? undefined : `${String(widths.reduce((sum, width) => sum + width, 0))}px`,
        }}
        aria-rowcount={windowed ? rows.length + 1 : undefined}
      >
        <caption className="sr-only">{caption}</caption>
        {widths !== undefined && (
          <colgroup>
            {columns.map((column, index) => (
              <col key={column.key} style={{ width: `${String(widths[index] ?? 0)}px` }} />
            ))}
          </colgroup>
        )}
        <thead>
          <tr ref={header} aria-rowindex={windowed ? 1 : undefined}>
            {columns.map((column) => (
              <th
                key={column.key}
                scope="col"
                aria-sort={column.sort}
                style={column.width === undefined ? undefined : { width: column.width }}
                className={`sticky top-0 border-b border-rule bg-ink-1 px-3.5 py-2 text-xs font-medium whitespace-nowrap text-text-3 ${column.align === 'end' ? 'text-right' : 'text-left'} ${columnClass(column, fixed)}`}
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
          ) : windowed ? (
            <WindowedRows columns={columns} rows={rows} rowKey={rowKey} selectedKey={selectedKey} />
          ) : (
            <AllRows columns={columns} rows={rows} rowKey={rowKey} selectedKey={selectedKey} />
          )}
        </tbody>
      </table>
    </div>
  )
}
