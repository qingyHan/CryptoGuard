import { useState } from 'react'

import { byNet, exchangeName, grossOf, netOf, routeText, SOURCE_TEXT, type Opportunity } from '@/domains/arbitrage'
import { Table, Tag } from '@/shared/ui'

import { CostWaterfall } from './CostWaterfall'
import { confidenceText, durationText, exchangeCountText, netTone, pctText, priceText, timeText } from './format'

type NetSort = 'desc' | 'asc' | undefined

const NEXT_SORT: Readonly<Record<'none' | 'desc' | 'asc', NetSort>> = { none: 'desc', desc: 'asc', asc: undefined }

/** The route in reading order: where it buys, then where it sells. */
const routeWords = (item: Opportunity): string =>
  item.route === undefined ? '路线未知' : `${exchangeName(item.route.low)} → ${exchangeName(item.route.high)}`

function SourceCell({ item }: { item: Opportunity }): React.JSX.Element {
  const label = item.sourceLabel ?? SOURCE_TEXT[item.sourceType] ?? '未知来源'
  const tone = item.sourceType === 'mainline_alert' ? 'ok' : 'warning'
  if (item.sources.length < 2) {
    return (
      <span className="inline-flex items-center gap-1.5">
        <Tag tone={tone}>{label}</Tag>
        {item.live && <Tag tone="brand">实时</Tag>}
      </span>
    )
  }
  return (
    <details className="text-xs">
      <summary className="cursor-pointer">
        <Tag tone={tone}>合并 {item.sources.length} 个来源</Tag>
      </summary>
      <ul className="mt-1 flex flex-col gap-0.5 text-text-2">
        {item.sources.map((source) => (
          <li key={source.type}>
            {source.label ?? SOURCE_TEXT[source.type] ?? source.type}
            {source.type === 'independent_job' ? '（毛价差）' : source.type === 'mainline_alert' ? '（净价差）' : ''}
          </li>
        ))}
      </ul>
      <p className="mt-1 text-text-3">
        采用的是{item.basis === 'NET' ? '净价差' : item.basis === 'GROSS' ? '毛价差' : '口径未知的价差'}报价
      </p>
    </details>
  )
}

/** The spread every bar's full width stands for: the largest gross or net spread shown, at least 0.5%. */
function scaleOf(items: readonly Opportunity[]): number {
  const spreads = items.flatMap((item) => [grossOf(item) ?? 0, netOf(item) ?? 0])
  return Math.max(0.5, ...spreads)
}

export interface OpportunityTableProps {
  items: readonly Opportunity[]
  /** Cards rather than a table. */
  narrow: boolean
  empty: React.ReactNode
}

/**
 * The opportunities, newest first (pushed ones on top), or by net spread when asked; an unknown net
 * spread counts as the smallest. Each row reads its cost waterfall left to right.
 */
export function OpportunityTable({ items, narrow, empty }: OpportunityTableProps): React.JSX.Element {
  const [sort, setSort] = useState<NetSort>(undefined)
  const rows = sort === undefined ? items : items.toSorted(byNet(sort))
  const scale = scaleOf(rows)

  const sortButton = (
    <button
      type="button"
      onClick={() => {
        setSort(NEXT_SORT[sort ?? 'none'])
      }}
      className="underline decoration-dotted underline-offset-2 hover:text-text-1"
    >
      净价差{sort === 'desc' ? ' ↓' : sort === 'asc' ? ' ↑' : ''}
      <span className="sr-only">
        {sort === undefined
          ? '，按检测时间排列；点击按净价差从高到低'
          : sort === 'desc'
            ? '，从高到低；点击改为从低到高'
            : '，从低到高；点击恢复按检测时间'}
      </span>
    </button>
  )

  if (narrow) {
    return (
      <div className="flex flex-col gap-3">
        <div className="flex justify-end text-xs text-text-3">排序：{sortButton}</div>
        {rows.length === 0 ? (
          empty
        ) : (
          <ul aria-label="套利机会" className="flex flex-col gap-2">
            {rows.map((item) => (
              <li key={item.key} className="flex flex-col gap-2 rounded-control border border-rule bg-ink-1 p-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="font-semibold text-text-1">{item.symbol}</span>
                  <span className={`tabular ${netTone(netOf(item))}`}>净 {pctText(netOf(item))}</span>
                </div>
                <p className="text-sm text-text-2">{routeWords(item)}</p>
                <CostWaterfall item={item} scale={scale} />
                <SourceCell item={item} />
                <p className="text-xs text-text-3 tabular">
                  买 {priceText(item.low.price)} · 卖 {priceText(item.high.price)} · 持续{' '}
                  {durationText(item.durationMs)} · {timeText(item.detectedAt)}
                </p>
              </li>
            ))}
          </ul>
        )}
      </div>
    )
  }

  return (
    <Table
      caption="套利机会"
      rowKey={(item) => item.key}
      rows={rows}
      empty={empty}
      columns={[
        {
          key: 'symbol',
          header: '交易对',
          render: (item) => <span className="font-semibold text-text-1">{item.symbol}</span>,
        },
        { key: 'source', header: '来源', render: (item) => <SourceCell item={item} /> },
        {
          key: 'route',
          header: '买入 → 卖出',
          render: (item) => (
            <span
              className="flex flex-col leading-tight"
              title={item.route === undefined ? undefined : routeText(item.route)}
            >
              <span>{routeWords(item)}</span>
              <span className="text-xs text-text-3 tabular">
                {priceText(item.low.price)} → {priceText(item.high.price)}
              </span>
            </span>
          ),
        },
        { key: 'waterfall', header: '成本瀑布', render: (item) => <CostWaterfall item={item} scale={scale} /> },
        {
          key: 'net',
          header: sortButton,
          sort: sort === 'desc' ? 'descending' : sort === 'asc' ? 'ascending' : 'none',
          align: 'end',
          render: (item) => <span className={netTone(netOf(item))}>{pctText(netOf(item))}</span>,
        },
        {
          key: 'confidence',
          header: '置信度',
          align: 'end',
          hideBelow: '5xl',
          render: (item) => confidenceText(item.confidence),
        },
        {
          key: 'duration',
          header: '持续',
          align: 'end',
          hideBelow: '6xl',
          render: (item) => durationText(item.durationMs),
        },
        {
          key: 'exchanges',
          header: '交易所数',
          hideBelow: '6xl',
          align: 'end',
          render: (item) => exchangeCountText(item.exchangeCount),
        },
        {
          key: 'at',
          header: '检测时间',
          hideBelow: '5xl',
          render: (item) => <span className="tabular">{timeText(item.detectedAt)}</span>,
        },
      ]}
    />
  )
}
