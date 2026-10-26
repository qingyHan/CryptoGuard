import { alertTypeText, LIFECYCLE_TEXT, type AlertRecord } from '@/domains/alerts'
import { useNow } from '@/shared/lib/clock'
import { useMediaQuery } from '@/shared/lib/media'
import { directionOf, formatAge } from '@/shared/lib/format'
import { Button, SeverityMark, Table } from '@/shared/ui'

import { changeText, localTime, priceText, utcTime } from './format'

interface RowActions {
  open: (record: AlertRecord) => void
  /** Opens the alert's Why report. */
  trace: (record: AlertRecord) => void
  acknowledge: (record: AlertRecord) => void
  resolve: (record: AlertRecord) => void
}

export interface AlertTableProps {
  records: readonly AlertRecord[]
  /** Record ids chosen for a batch action. */
  selected: ReadonlySet<number>
  onSelect: (recordIds: ReadonlySet<number>) => void
  /** The alert whose detail is open. */
  current: number | undefined
  actions: RowActions
  /** A write is under way: row actions wait. */
  busy: boolean
}

/** From this width the alerts are a table; narrower screens list them as cards. */
const WIDE_TABLE = '(min-width: 1024px)'

const CHANGE_TONE = { up: 'text-up-fg', down: 'text-down-fg', flat: 'text-text-2' } as const

/** What the alert is about, and the way into its detail. */
function Subject({ record, onOpen }: { record: AlertRecord; onOpen: () => void }): React.JSX.Element {
  return (
    <button
      type="button"
      onClick={onOpen}
      title={record.message}
      className={`max-w-full truncate text-left hover:underline ${record.unread ? 'font-semibold text-text-1' : 'text-text-2'}`}
    >
      {record.unread && <span className="sr-only">未读：</span>}
      {record.message === '' ? '（无说明）' : record.message}
    </button>
  )
}

/**
 * A row's lifecycle actions (acknowledge while open, resolve until resolved) and the way into its detail,
 * where the rest are (chart, investigation, deletion).
 */
function RowControls({
  record,
  actions,
  busy,
}: {
  record: AlertRecord
  actions: RowActions
  busy: boolean
}): React.JSX.Element {
  return (
    <div className="flex items-center justify-end gap-1">
      {record.lifecycle === 'open' && (
        <Button size="sm" variant="action" disabled={busy} onClick={() => actions.acknowledge(record)}>
          确认
        </Button>
      )}
      {record.lifecycle !== 'resolved' && (
        <Button size="sm" variant="action" disabled={busy} onClick={() => actions.resolve(record)}>
          解除
        </Button>
      )}
      <Button size="sm" variant="action" onClick={() => actions.trace(record)}>
        追因
      </Button>
      <Button size="sm" variant="action" onClick={() => actions.open(record)}>
        详情
      </Button>
    </div>
  )
}

/** The trigger time: how long ago, with the local and UTC moment on hover. */
function TriggerTime({ at, now }: { at: number | undefined; now: number }): React.JSX.Element {
  if (at === undefined) return <span className="text-text-3">时间未知</span>
  return (
    <time dateTime={new Date(at).toISOString()} title={`${localTime(at)}（${utcTime(at)}）`}>
      {formatAge(at, now)}
    </time>
  )
}

/**
 * The alerts of the current page. The lifecycle actions sit on the row (acknowledge while open, resolve
 * until resolved); the rest are in its menu. Unread rows read in bold and say so to screen readers.
 */
export function AlertTable({
  records,
  selected,
  onSelect,
  current,
  actions,
  busy,
}: AlertTableProps): React.JSX.Element {
  const now = useNow()
  const wide = useMediaQuery(WIDE_TABLE)
  const allSelected = records.length > 0 && records.every((record) => selected.has(record.recordId))
  const toggle = (recordId: number): void => {
    const next = new Set(selected)
    if (next.has(recordId)) next.delete(recordId)
    else next.add(recordId)
    onSelect(next)
  }
  if (!wide) {
    return (
      <ul aria-label="预警列表" className="flex flex-col divide-y divide-rule rounded-panel border border-rule">
        {records.map((record) => (
          <li
            key={record.recordId}
            aria-current={record.recordId === current ? 'true' : undefined}
            className="flex flex-col gap-2 p-3 aria-[current=true]:bg-brand/8"
          >
            <div className="flex flex-wrap items-center gap-2 text-sm">
              <input
                type="checkbox"
                aria-label={`选择预警 ${record.alertId}`}
                checked={selected.has(record.recordId)}
                onChange={() => {
                  toggle(record.recordId)
                }}
              />
              {record.severity === undefined ? (
                <span className="text-text-3">级别未知</span>
              ) : (
                <SeverityMark severity={record.severity} />
              )}
              <span className="font-semibold text-text-1">{alertTypeText(record.type)}</span>
              {record.symbol !== undefined && <span className="text-text-2">{record.symbol}</span>}
              <span className="ml-auto text-xs text-text-3">
                <TriggerTime at={record.triggeredAt} now={now} />
              </span>
            </div>
            <Subject record={record} onOpen={() => actions.open(record)} />
            {/* The facts on one line and the actions on their own, so neither is squeezed on a phone. */}
            <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs whitespace-nowrap text-text-3">
              <span>{LIFECYCLE_TEXT[record.lifecycle]}</span>
              {record.dedupCount > 1 && <span>聚合 ×{record.dedupCount}</span>}
              <span className="tabular">{priceText(record.price)}</span>
            </div>
            <div className="-mx-1">
              <RowControls record={record} actions={actions} busy={busy} />
            </div>
          </li>
        ))}
      </ul>
    )
  }
  return (
    <Table
      caption="预警列表"
      rows={records}
      rowKey={(record) => String(record.recordId)}
      selectedKey={current === undefined ? undefined : String(current)}
      columns={[
        {
          key: 'select',
          header: (
            <input
              type="checkbox"
              aria-label="选择本页全部预警"
              checked={allSelected}
              onChange={() => {
                onSelect(allSelected ? new Set() : new Set(records.map((record) => record.recordId)))
              }}
            />
          ),
          render: (record) => (
            <input
              type="checkbox"
              aria-label={`选择预警 ${record.alertId}`}
              checked={selected.has(record.recordId)}
              onChange={() => {
                toggle(record.recordId)
              }}
            />
          ),
        },
        {
          key: 'severity',
          header: '严重度',
          render: (record) =>
            record.severity === undefined ? (
              <span className="text-text-3">未知</span>
            ) : (
              <SeverityMark severity={record.severity} />
            ),
        },
        {
          key: 'symbol',
          header: '交易对',
          render: (record) => record.symbol ?? <span className="text-text-3">—</span>,
        },
        { key: 'type', header: '类型', hideBelow: '5xl', render: (record) => alertTypeText(record.type) },
        {
          key: 'message',
          header: '信息',
          fill: true,
          render: (record) => <Subject record={record} onOpen={() => actions.open(record)} />,
        },
        { key: 'lifecycle', header: '状态', render: (record) => LIFECYCLE_TEXT[record.lifecycle] },
        {
          key: 'dedup',
          header: '聚合',
          hideBelow: '6xl',
          align: 'end',
          render: (record) => (record.dedupCount > 1 ? `×${String(record.dedupCount)}` : '—'),
        },
        { key: 'price', header: '价格', align: 'end', hideBelow: '4xl', render: (record) => priceText(record.price) },
        {
          key: 'change',
          header: '涨跌',
          hideBelow: '6xl',
          align: 'end',
          render: (record) => (
            <span
              className={
                record.changePercent === undefined ? 'text-text-3' : CHANGE_TONE[directionOf(record.changePercent)]
              }
            >
              {changeText(record.changePercent)}
            </span>
          ),
        },
        {
          key: 'time',
          header: '触发',
          render: (record) => <TriggerTime at={record.triggeredAt} now={now} />,
        },
        {
          key: 'actions',
          header: <span className="sr-only">操作</span>,
          render: (record) => <RowControls record={record} actions={actions} busy={busy} />,
        },
      ]}
    />
  )
}
