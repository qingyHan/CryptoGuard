import type { ReactNode } from 'react'

import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '@/shared/charts'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import { useMediaQuery } from '@/shared/lib/media'
import { Delta, Panel, Table } from '@/shared/ui'

import { drawdownOf, fillCounts, returnOf, type Fill, type RunResult } from '../model/result'

const UNKNOWN = '未提供'
/** Fills listed at most; a tick-by-tick run can have thousands. */
const FILL_LIMIT = 500

const TIME = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

const usd = (value: number | undefined): string => (value === undefined ? UNKNOWN : `$${formatNumber(value)}`)
const ratio = (value: number | undefined): string => (value === undefined ? UNKNOWN : formatNumber(value))
const pct = (value: number | undefined): string => (value === undefined ? UNKNOWN : `${formatNumber(value)}%`)
const signedPct = (value: number | undefined): ReactNode => (value === undefined ? UNKNOWN : <Delta value={value} />)

/** The equity's return over the initial capital, for the chart's summary; not computable without capital. */
export function equityReturnText(equity: number, initial: number): string {
  const value = returnOf(equity, initial)
  return value === undefined ? '不可计算' : `${formatSigned(value)}%`
}

interface Metric {
  label: string
  value: ReactNode
  note?: string | undefined
}

function MetricGroup({
  title,
  note,
  metrics,
}: {
  title: string
  note?: string
  metrics: readonly Metric[]
}): React.JSX.Element {
  return (
    <section aria-label={title} className="flex flex-col gap-2">
      <h3 className="text-sm font-semibold text-text-1">{title}</h3>
      {note !== undefined && <p className="text-xs text-text-3">{note}</p>}
      <dl className="grid grid-cols-2 gap-x-4 gap-y-3">
        {metrics.map((metric) => (
          <div key={metric.label} className="flex flex-col gap-0.5">
            <dt className="text-xs text-text-2">{metric.label}</dt>
            <dd className="m-0 text-md font-semibold text-text-1 tabular">{metric.value}</dd>
            {metric.note !== undefined && <dd className="m-0 text-xs text-text-3">{metric.note}</dd>}
          </div>
        ))}
      </dl>
    </section>
  )
}

const MARK: Readonly<Record<Fill['side'], Omit<ChartMarker, 'at'>>> = {
  BUY: { position: 'below', shape: 'arrow-up', tone: 'up' },
  SELL: { position: 'above', shape: 'arrow-down', tone: 'down' },
}

export interface ResultViewProps {
  /** The metrics panel's title: 「回测结果统计」, 「模拟盘绩效」. */
  title: string
  /** Shown beside the title: the run or the account, links, the profit or loss. */
  tools?: ReactNode
  result: RunResult
  /** The capital the run started with: the equity curve's reference line and the base of every return. */
  initialCash: number | undefined
  /** Words over the metrics, when the figures need a caveat (a paper account still holding, say). */
  caveat?: ReactNode
  /** What becomes of a position still open, for the closed rounds: a backtest closes it at the end, a paper account does not. */
  openPosition: string
  /** Replaces the backend's total return and final capital, when they are known to be wrong. */
  overrides?: {
    totalReturnPct: number | undefined
    finalCapital: number | undefined
    annualizedReturnPct: number | undefined
    note: string
  }
}

/**
 * A run's result: the metrics in three groups (returns, risk, the quality of the closed rounds) with
 * the backend's definitions, the equity curve with each fill marked and the drawdown under it, and the
 * fills. Unknown figures say so; a profit factor without a losing round says that rather than a number.
 */
export function ResultView({
  title,
  tools,
  result,
  initialCash,
  caveat,
  openPosition,
  overrides,
}: ResultViewProps): React.JSX.Element {
  const wide = useMediaQuery('(min-width: 768px)')
  const counts = fillCounts(result)
  // Without a closed round the backend writes 0 for the win rate and the averages: there is nothing to rate.
  const noRounds = result.closedRounds === 0
  const initial = initialCash ?? result.equity[0]?.equity
  const last = result.equity.at(-1)
  const costs =
    result.totalFees === undefined && result.totalSlippage === undefined
      ? undefined
      : (result.totalFees ?? 0) + (result.totalSlippage ?? 0)
  const totalReturn = overrides === undefined ? result.totalReturnPct : overrides.totalReturnPct
  const finalCapital = overrides === undefined ? result.finalCapital : overrides.finalCapital
  const annualized = overrides === undefined ? result.annualizedReturnPct : overrides.annualizedReturnPct
  const series: ChartSeries[] = [
    {
      id: 'equity',
      kind: 'line',
      tone: 'brand',
      points: result.equity.map((point) => ({ at: point.at, value: point.equity })),
      markers: result.fills.flatMap((fill) => (fill.at === undefined ? [] : [{ at: fill.at, ...MARK[fill.side] }])),
    },
  ]
  const drawdown = initial === undefined ? [] : drawdownOf(result.equity, initial)
  const shownFills = result.fills.slice(0, FILL_LIMIT)

  return (
    <>
      <Panel title={title} primary {...(tools === undefined ? {} : { tools })}>
        <div className="flex flex-col gap-5">
          {caveat}
          {overrides !== undefined && <p className="text-xs text-warning-fg">{overrides.note}</p>}
          <div className="grid gap-6 lg:grid-cols-3">
            <MetricGroup
              title="收益"
              metrics={[
                { label: '总收益率', value: signedPct(totalReturn) },
                {
                  label: '年化收益率',
                  value: signedPct(annualized),
                  note: '按 365 天外推；区间越短，外推放大得越厉害',
                },
                {
                  label: '最终资金',
                  value: usd(finalCapital),
                  note: initial === undefined ? undefined : `初始资金 ${usd(initial)}`,
                },
                {
                  label: '交易成本',
                  value: usd(costs),
                  note: '手续费与滑点合计：滑点体现在成交价中，手续费从现金扣除，二者均已计入盈亏',
                },
              ]}
            />
            <MetricGroup
              title="风险"
              note="回撤从初始资金起算；夏普、Sortino 基于逐 bar 收益，无风险利率为 0"
              metrics={[
                {
                  label: '最大回撤',
                  value:
                    result.maxDrawdownPct === undefined ? (
                      UNKNOWN
                    ) : (
                      <span className="text-down-fg">{pct(result.maxDrawdownPct)}</span>
                    ),
                },
                { label: '夏普比率', value: ratio(result.sharpe) },
                { label: 'Sortino', value: ratio(result.sortino) },
                { label: 'Calmar', value: ratio(result.calmar) },
              ]}
            />
            <MetricGroup
              title="交易质量"
              note={`只统计已平仓的回合（卖出）；${openPosition}`}
              metrics={[
                { label: '平仓回合', value: result.closedRounds ?? UNKNOWN, note: `共 ${String(counts.fills)} 条成交` },
                { label: '胜率', value: noRounds ? '无平仓回合' : pct(result.winRatePct) },
                {
                  label: '盈利 / 亏损回合',
                  value: `${result.winningRounds === undefined ? '—' : String(result.winningRounds)} / ${result.losingRounds === undefined ? '—' : String(result.losingRounds)}`,
                },
                {
                  label: 'Profit Factor',
                  value: noRounds ? '无平仓回合' : result.noLosingRound ? '无亏损回合' : ratio(result.profitFactor),
                  note: !noRounds && result.noLosingRound ? '没有亏损的回合，比值无意义' : undefined,
                },
                { label: '平均盈利', value: noRounds ? '—' : pct(result.avgProfitPct), note: '相对初始资金' },
                { label: '平均亏损', value: noRounds ? '—' : pct(result.avgLossPct), note: '相对初始资金' },
              ]}
            />
          </div>
        </div>
      </Panel>

      <Panel title="收益曲线" question="权益与回撤；▲ 买入、▼ 卖出">
        {result.equity.length === 0 ? (
          <p className="text-sm text-text-3">还没有权益数据。</p>
        ) : (
          <div className="flex flex-col gap-3">
            <TimeSeriesChart
              label="权益曲线"
              summary={`${String(result.equity.length)} 个点，期末权益 ${usd(last?.equity)}，相对初始资金 ${
                last === undefined || initial === undefined ? '不可计算' : equityReturnText(last.equity, initial)
              }；买入 ${String(counts.fills - counts.rounds)} 次，卖出 ${String(counts.rounds)} 次`}
              series={series}
              height={240}
              valueFormat={(value) => formatNumber(value)}
            />
            {drawdown.length > 0 && (
              <TimeSeriesChart
                label="回撤"
                summary={`回撤最深 ${pct(Math.min(...drawdown.map((point) => point.value)))}`}
                series={[{ id: 'drawdown', kind: 'area', tone: 'critical', points: drawdown }]}
                height={110}
                valueFormat={(value) => `${formatNumber(value)}%`}
              />
            )}
          </div>
        )}
      </Panel>

      <Panel title="成交记录" question={`${String(counts.fills)} 条成交，${String(counts.rounds)} 个平仓回合`}>
        {result.fills.length === 0 ? (
          <p className="text-sm text-text-3">没有成交。</p>
        ) : (
          <div className="flex flex-col gap-2">
            {result.fills.length > FILL_LIMIT && (
              <p className="text-xs text-text-3">
                共 {result.fills.length} 条，这里列出前 {FILL_LIMIT} 条。
              </p>
            )}
            {!wide ? (
              <ul aria-label="成交记录" className="flex flex-col divide-y divide-rule">
                {shownFills.map((fill) => (
                  <li
                    key={`${String(fill.at)}-${fill.side}-${String(fill.price)}-${String(fill.quantity)}`}
                    className="flex flex-col gap-0.5 py-2 text-sm"
                  >
                    <span className="flex flex-wrap items-center justify-between gap-2">
                      {fill.side === 'BUY' ? (
                        <span className="text-up-fg">买入</span>
                      ) : (
                        <span className="text-down-fg">卖出</span>
                      )}
                      <span className="tabular">
                        {usd(fill.price)} × {fill.quantity === undefined ? UNKNOWN : formatNumber(fill.quantity, 4)}
                      </span>
                    </span>
                    <span className="flex flex-wrap justify-between gap-2 text-xs text-text-3">
                      <span>{fill.at === undefined ? '时间未知' : TIME.format(fill.at)}</span>
                      {fill.side === 'SELL' && (
                        <span>盈亏 {fill.profit === undefined ? UNKNOWN : <Delta value={fill.profit} unit="" />}</span>
                      )}
                    </span>
                    <span className="text-xs break-all text-text-3">{fill.signal ?? '策略触发'}</span>
                  </li>
                ))}
              </ul>
            ) : (
              <Table
                caption="成交记录"
                rowKey={(fill) => `${String(fill.at)}-${fill.side}-${String(fill.price)}-${String(fill.quantity)}`}
                rows={shownFills}
                columns={[
                  {
                    key: 'at',
                    header: '时间',
                    render: (fill) => (fill.at === undefined ? '时间未知' : TIME.format(fill.at)),
                  },
                  {
                    key: 'side',
                    header: '方向',
                    render: (fill) =>
                      fill.side === 'BUY' ? (
                        <span className="text-up-fg">买入</span>
                      ) : (
                        <span className="text-down-fg">卖出</span>
                      ),
                  },
                  { key: 'price', header: '成交价', align: 'end', render: (fill) => usd(fill.price) },
                  {
                    key: 'quantity',
                    header: '数量',
                    align: 'end',
                    render: (fill) => (fill.quantity === undefined ? UNKNOWN : formatNumber(fill.quantity, 4)),
                  },
                  {
                    key: 'profit',
                    header: '盈亏',
                    align: 'end',
                    render: (fill) =>
                      fill.side === 'BUY' ? (
                        '—'
                      ) : fill.profit === undefined ? (
                        UNKNOWN
                      ) : (
                        <Delta value={fill.profit} unit="" />
                      ),
                  },
                  { key: 'signal', header: '信号', render: (fill) => fill.signal ?? '策略触发' },
                ]}
              />
            )}
          </div>
        )}
      </Panel>
    </>
  )
}
