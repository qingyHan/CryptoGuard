import {
  exchangeOf,
  partsOf,
  type RollingTrust,
  type SourceComparison as Comparison,
  type SourceComparisonRow,
} from '@/domains/market'
import { CONNECTION_TEXT, connectionStateOf, type ConnectionState, type SourcesHealth } from '@/domains/monitor'
import { Fragment, type ReactNode } from 'react'

import { useNow } from '@/shared/lib/clock'
import { formatAge, formatNumber, formatPercent, formatSigned } from '@/shared/lib/format'
import { useMediaQuery } from '@/shared/lib/media'
import { type BandReading, Caveat, Table, ToleranceBand } from '@/shared/ui'

import { digitsFor } from './figures'
import type { View } from '@/shared/lib/errors'

const STATE_TEXT: Readonly<Record<SourceComparisonRow['state'], string>> = {
  adopted: '采纳',
  'down-weighted': '降权',
  excluded: '剔除',
}

const STATE_TONE: Readonly<Record<SourceComparisonRow['state'], string>> = {
  adopted: 'text-consensus-fg',
  'down-weighted': 'text-drift-fg',
  excluded: 'text-quarantine-fg',
}

const ROLLING_TEXT: Readonly<Record<RollingTrust['status'], string>> = {
  current: '快照时有效',
  missing: '评分缺失',
  invalid: '评分无效',
  future: '评分时间超前',
  stale: '评估时已过期',
  error: '评分读取失败',
  unknown: '资格未知',
}

type Connection = { state: ConnectionState; symbols: number | undefined }

/** One fact about a source: a table column on wide screens, a line of its card on phones. */
interface SourceColumn {
  key: string
  header: string
  align?: 'start' | 'end'
  render: (row: SourceComparisonRow) => ReactNode
}

/**
 * A source's heartbeat as the collector reports it, apart from whether it has a quote: read as the
 * status center reads it. When the read failed, nothing is known now, so nothing is shown as current.
 */
function connectionOf(name: string, sources: View<SourcesHealth>): Connection {
  const health = sources.data
  const connection = health?.connections.find((each) => each.name === name)
  if (sources.failed || health === undefined || connection === undefined)
    return { state: 'unknown', symbols: undefined }
  return { state: connectionStateOf(connection, health), symbols: connection.activeSymbols }
}

const CONNECTION_TONE: Readonly<Record<ConnectionState, string>> = {
  up: 'text-consensus-fg',
  late: 'text-warning-fg',
  down: 'text-critical-fg',
  unknown: 'text-text-3',
}

function ConnectionCell({ connection }: { connection: Connection }): React.JSX.Element {
  return (
    <span className={CONNECTION_TONE[connection.state]}>
      {CONNECTION_TEXT[connection.state]}
      {connection.state === 'up' &&
        ` · ${connection.symbols === undefined ? '数量未知' : `${String(connection.symbols)} 个交易对`}`}
    </span>
  )
}

function RollingCell({ trust, now }: { trust: RollingTrust | undefined; now: number }): React.JSX.Element {
  if (trust === undefined) return <span className="text-text-3">—</span>
  return (
    <span className="flex flex-col gap-0.5">
      <span className={trust.status === 'current' ? 'text-text-1' : 'text-text-2'}>
        {ROLLING_TEXT[trust.status]} · {trust.score === undefined ? '—' : trust.score.toFixed(3)}
      </span>
      {trust.status !== 'current' && trust.factor !== undefined && (
        <span className="text-xs text-text-3">按默认因子 {String(trust.factor)} 计算，不是评分</span>
      )}
      <span className="text-xs text-text-3">
        {trust.evaluatedAt === undefined ? '评估时间未知' : `评估于 ${formatAge(trust.evaluatedAt, now)}`}
      </span>
    </span>
  )
}

function readingsOf(rows: readonly SourceComparisonRow[]): BandReading[] {
  return rows.flatMap((row) =>
    row.offsetBps === undefined
      ? []
      : [
          {
            name: exchangeOf(row.name).label,
            offset: row.offsetBps,
            state: row.state === 'adopted' ? 'consensus' : 'drift',
          },
        ],
  )
}

function columnsOf(sources: View<SourcesHealth>, now: number): readonly SourceColumn[] {
  return [
    {
      key: 'source',
      header: '来源',
      render: (row) => {
        const { label, mark } = exchangeOf(row.name)
        return (
          <span className="flex items-center gap-2 font-medium text-text-1">
            {mark !== undefined && <img src={mark} alt="" className="size-5 rounded-cell" />}
            {label}
          </span>
        )
      },
    },
    {
      key: 'connection',
      header: '连通',
      render: (row) => <ConnectionCell connection={connectionOf(row.name, sources)} />,
    },
    {
      key: 'price',
      header: '报价',
      align: 'end',
      render: (row) =>
        row.price === undefined ? (
          <span className="text-text-3">无报价</span>
        ) : (
          <span className="tabular">{formatNumber(row.price, digitsFor(row.price))}</span>
        ),
    },
    {
      key: 'offset',
      header: '偏离',
      align: 'end',
      render: (row) =>
        row.offsetBps === undefined ? (
          <span className="text-text-3">—</span>
        ) : (
          <span className="tabular">{formatSigned(row.offsetBps, 1)} bp</span>
        ),
    },
    {
      key: 'fusion',
      header: '融合',
      render: (row) => (
        <span className="flex flex-col gap-0.5">
          <span className={`font-medium ${STATE_TONE[row.state]}`}>{STATE_TEXT[row.state]}</span>
          {row.state === 'excluded' ? (
            <span className="text-xs text-text-3">{row.excludedBecause}</span>
          ) : (
            <span className="text-xs text-text-3 tabular">
              权重 {row.weight === undefined ? '—' : row.weight.toFixed(3)}
              {row.share !== undefined && ` · 占 ${formatPercent(row.share)}`}
            </span>
          )}
        </span>
      ),
    },
    {
      key: 'rolling',
      header: '滚动信任',
      render: (row) => <RollingCell trust={row.rollingTrust} now={now} />,
    },
  ]
}

function SourceCards({
  label,
  rows,
  columns,
}: {
  label: string
  rows: readonly SourceComparisonRow[]
  columns: readonly SourceColumn[]
}): React.JSX.Element {
  return (
    <ul aria-label={label} className="flex flex-col gap-2">
      {rows.map((row) => (
        <li key={row.name} className="rounded-control border border-rule bg-ink-1 p-3">
          <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-1.5 text-sm">
            {columns.map((column) => {
              const render = column.render
              return (
                <Fragment key={column.key}>
                  <dt className="text-xs text-text-3">{column.header}</dt>
                  <dd className="min-w-0">{render(row)}</dd>
                </Fragment>
              )
            })}
          </dl>
        </li>
      ))}
    </ul>
  )
}

export interface SourceComparisonProps {
  symbol: string
  comparison: Comparison | undefined
  /** The REST snapshot (weights, trust) could not be refreshed; what is shown is from before. */
  snapshotFailed: boolean
  sources: View<SourcesHealth>
}

/**
 * Each exchange behind the fused price, side by side: whether it is connected, whether it has a quote
 * and how far that is from the fused price, and whether the fusion took it in and with what weight.
 */
export function SourceComparison({
  symbol,
  comparison,
  snapshotFailed,
  sources,
}: SourceComparisonProps): React.JSX.Element {
  const now = useNow()
  const { base } = partsOf(symbol)
  const rows = comparison?.rows ?? []
  const readings = readingsOf(rows)
  const priced = rows.filter((row) => row.price !== undefined)
  const wide = useMediaQuery('(min-width: 768px)')
  const columns = columnsOf(sources, now)
  return (
    <section aria-labelledby="market-sources" className="flex flex-col gap-5 rounded-panel bg-ink-1 p-6 shadow-panel">
      <div className="flex flex-col gap-1">
        <h2 id="market-sources" className="text-md font-semibold text-text-1">
          多源对比
        </h2>
        <p className="text-xs text-text-3">
          融合价取各来源报价的加权中位数，总是某一来源的真实报价；权重 = 基础权重 × 数据质量 × 滚动信任 ×
          偏离惩罚，不是份额。
        </p>
      </div>
      {comparison === undefined ? (
        <p className="text-sm text-text-3">{snapshotFailed ? '多源报价暂不可用，稍后会自动重试' : '读取中…'}</p>
      ) : (
        <>
          {readings.length > 0 && (
            <ToleranceBand
              readings={readings}
              unit="bp"
              width={640}
              label={`${base} 各来源相对融合价的偏离：${String(priced.length)} 个有报价，${String(rows.length - priced.length)} 个没有`}
            />
          )}
          {wide ? (
            <Table caption={`${base} 各来源对比`} rowKey={(row) => row.name} rows={rows} columns={columns} />
          ) : (
            <SourceCards label={`${base} 各来源对比`} rows={rows} columns={columns} />
          )}
          {snapshotFailed && <Caveat>权重与信任刷新失败，显示的是上次的快照。</Caveat>}
          {sources.failed && (
            <p className="text-xs text-text-3">
              {sources.denied ? '无权读取交易所连通状态，按未知显示。' : '交易所连通状态读取失败，按未知显示。'}
            </p>
          )}
          <p className="text-xs text-text-3">
            滚动信任只表示快照评估时的资格；默认因子不代表有效评分，也不是预测概率。
          </p>
        </>
      )}
    </section>
  )
}
