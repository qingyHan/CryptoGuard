import { XIcon } from '@phosphor-icons/react/dist/csr/X'
import { useState } from 'react'

import {
  exchangeName,
  EXCHANGES,
  hasConditions,
  REASON_CODES,
  reasonMeaning,
  reasonName,
  type DqQuery,
  type QuarantineRow,
} from '@/domains/dq'
import { failureText } from '@/shared/lib/errors'
import { Button, ErrorState, KeyValueList, SelectField, Table, Tag } from '@/shared/ui'

import { countText, latencyText, priceText, scoreText, timeText } from './format'

export interface QuarantineRowsProps {
  query: DqQuery
  rows: readonly QuarantineRow[]
  /** The rows of the query are being read, or that read failed: none are shown meanwhile. */
  pending: { failed: boolean; error: unknown; retry: () => void } | undefined
  /** Pairs offered as a condition. */
  symbols: readonly string[]
  /** A new query; it applies at once and goes to the address. */
  onQuery: (query: DqQuery) => void
}

function Filters({ query, symbols, onQuery }: Omit<QuarantineRowsProps, 'rows' | 'pending'>): React.JSX.Element {
  const change = (next: Partial<DqQuery>): void => {
    onQuery({ ...query, ...next })
  }
  const chips = [
    ...(query.symbol === undefined ? [] : [{ key: 'symbol', text: query.symbol, clear: { symbol: undefined } }]),
    ...(query.exchange === undefined
      ? []
      : [{ key: 'exchange', text: exchangeName(query.exchange), clear: { exchange: undefined } }]),
    ...(query.reasonCode === undefined
      ? []
      : [{ key: 'reason', text: reasonName(query.reasonCode), clear: { reasonCode: undefined } }]),
  ]
  return (
    <section aria-label="筛选条件" className="flex flex-col gap-3">
      <div className="grid grid-cols-2 items-end gap-3 sm:flex sm:flex-wrap">
        <SelectField
          label="交易对"
          value={query.symbol}
          any="全部交易对"
          options={symbols.map((symbol) => ({ value: symbol, label: symbol }))}
          onChange={(symbol) => {
            change({ symbol })
          }}
        />
        <SelectField
          label="交易所"
          value={query.exchange}
          any="全部交易所"
          options={EXCHANGES}
          onChange={(exchange) => {
            change({ exchange })
          }}
        />
        <SelectField
          label="原因"
          value={query.reasonCode}
          any="全部原因"
          options={REASON_CODES.map((reason) => ({ value: reason.code, label: reason.name }))}
          onChange={(reasonCode) => {
            change({ reasonCode })
          }}
          className="col-span-2 sm:col-span-1"
        />
      </div>
      {hasConditions(query) && (
        <div className="flex flex-wrap items-center gap-2">
          <ul aria-label="当前条件" className="flex flex-wrap gap-2">
            {chips.map((chip) => (
              <li key={chip.key}>
                <button
                  type="button"
                  aria-label={`清除条件：${chip.text}`}
                  onClick={() => {
                    change(chip.clear)
                  }}
                  className="hover:bg-ink-3 inline-flex h-7 items-center gap-1 rounded-control bg-ink-2 px-2 text-xs text-text-1"
                >
                  {chip.text}
                  <XIcon size={12} aria-hidden="true" />
                </button>
              </li>
            ))}
          </ul>
          <Button
            size="sm"
            variant="ghost"
            onClick={() => {
              onQuery({ symbol: undefined, exchange: undefined, reasonCode: undefined })
            }}
          >
            清除全部条件
          </Button>
        </div>
      )}
    </section>
  )
}

function RowDetail({ row, onClose }: { row: QuarantineRow; onClose: () => void }): React.JSX.Element {
  const meaning = row.reasonCode === undefined ? undefined : reasonMeaning(row.reasonCode)
  return (
    <section aria-label="隔离详情" className="flex flex-col gap-3 rounded-panel bg-ink-0 p-4">
      <div className="flex items-start justify-between gap-2">
        <h3 className="text-sm font-semibold text-text-1">
          {row.symbol} · {row.exchange === undefined ? '交易所未知' : exchangeName(row.exchange)}
        </h3>
        <Button size="sm" variant="ghost" onClick={onClose}>
          关闭
        </Button>
      </div>
      <p className="text-sm text-text-2">
        {row.reasonCode === undefined ? '原因未知' : `${reasonName(row.reasonCode)}（${row.reasonCode}）`}
        {meaning !== undefined && `：${meaning}`}
      </p>
      <KeyValueList
        items={[
          { key: '原因详情', value: row.reasonDetail ?? '—' },
          { key: '阶段', value: row.stage ?? '—' },
          { key: 'DQ 分', value: scoreText(row.dqScore) },
          { key: '延迟', value: latencyText(row.latencyMs) },
          { key: '价格', value: priceText(row.price) },
          { key: '数量', value: priceText(row.quantity) },
          { key: '成交额', value: priceText(row.quoteQuantity) },
          { key: '方向', value: row.side ?? '—' },
          { key: '成交 ID', value: row.tradeId ?? '—' },
          { key: '原始交易对', value: row.sourceSymbol ?? '—' },
          { key: '事件时间', value: timeText(row.eventTime) },
          { key: '隔离时间', value: timeText(row.quarantinedAt) },
          { key: '来源', value: row.live ? '实时推送' : '读取' },
        ]}
      />
    </section>
  )
}

/** The quarantined trades under the conditions, newest first; a row opens its full record beside the table. */
export function QuarantineRows({ query, rows, pending, symbols, onQuery }: QuarantineRowsProps): React.JSX.Element {
  const [openKey, setOpenKey] = useState<string | undefined>(undefined)
  const open = rows.find((row) => row.key === openKey)
  return (
    <div className="flex flex-col gap-4">
      <Filters query={query} symbols={symbols} onQuery={onQuery} />
      {pending !== undefined ? (
        pending.failed ? (
          <ErrorState title="符合条件的隔离事件读取失败" onRetry={pending.retry}>
            {failureText(pending.error)}
          </ErrorState>
        ) : (
          <p aria-busy="true" className="py-6 text-sm text-text-3">
            正在读取符合条件的隔离事件…
          </p>
        )
      ) : (
        <div className="@container grid gap-4 @5xl:grid-cols-[minmax(0,1fr)_20rem]">
          <Table
            caption="隔离明细"
            rows={rows}
            rowKey={(row) => row.key}
            selectedKey={open?.key}
            empty={
              <p className="px-3.5 py-6 text-sm text-text-3">
                {hasConditions(query) ? '当前条件没有匹配的隔离事件。' : '最近窗口内暂无隔离事件。'}
              </p>
            }
            columns={[
              {
                key: 'symbol',
                header: '交易对',
                render: (row) => (
                  <button
                    type="button"
                    aria-label={`查看 ${row.symbol} 的隔离详情`}
                    onClick={() => {
                      setOpenKey(row.key === openKey ? undefined : row.key)
                    }}
                    className="inline-flex items-center gap-1.5 font-medium text-brand hover:underline"
                  >
                    {row.symbol}
                    {row.live && <Tag tone="brand">实时</Tag>}
                  </button>
                ),
              },
              {
                key: 'exchange',
                header: '交易所',
                render: (row) => (row.exchange === undefined ? '—' : exchangeName(row.exchange)),
              },
              {
                key: 'reason',
                header: '原因',
                render: (row) =>
                  row.reasonCode === undefined ? '—' : <span title={row.reasonCode}>{reasonName(row.reasonCode)}</span>,
              },
              { key: 'score', header: 'DQ 分', align: 'end', render: (row) => scoreText(row.dqScore) },
              {
                key: 'latency',
                header: '延迟',
                align: 'end',
                render: (row) => latencyText(row.latencyMs),
                hideBelow: '3xl',
              },
              { key: 'stage', header: '阶段', render: (row) => row.stage ?? '—', hideBelow: '4xl' },
              {
                key: 'detail',
                header: '原因详情',
                fill: true,
                render: (row) => <span title={row.reasonDetail}>{row.reasonDetail ?? '—'}</span>,
                hideBelow: '5xl',
              },
              { key: 'at', header: '隔离时间', render: (row) => timeText(row.quarantinedAt) },
            ]}
          />
          {open !== undefined && (
            <RowDetail
              row={open}
              onClose={() => {
                setOpenKey(undefined)
              }}
            />
          )}
        </div>
      )}
      <p className="text-xs text-text-3">共 {countText(rows.length)} 条（最多显示 120 条，实时推送的排在最前）。</p>
    </div>
  )
}
