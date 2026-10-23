import { useQueries, type UseQueryResult } from '@tanstack/react-query'

import { diffText, executionQueries, MAX_COMPARED, strategyOf, type RecentRun } from '@/domains/execution'
import { TimeSeriesChart, type ChartSeries, type ChartTone } from '@/shared/charts'
import { ApiError, failureText } from '@/shared/lib/errors'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import { useMediaQuery } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'
import { Button, ErrorState, Notice, Panel, Table } from '@/shared/ui'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})
const timeText = (at: number | undefined): string => (at === undefined ? '—' : TIME.format(at))
const pctText = (value: number | undefined): string => (value === undefined ? '—' : `${formatSigned(value)}%`)
const usd = (value: number | undefined): string => (value === undefined ? '—' : `$${formatNumber(value)}`)
const short = (runId: string): string => runId.slice(0, 8)

/** The compared runs' tones, in order, and how the legend names each colour. */
const TONES: readonly { tone: ChartTone; swatch: string }[] = [
  { tone: 'brand', swatch: 'bg-brand' },
  { tone: 'warning', swatch: 'bg-warning' },
  { tone: 'consensus', swatch: 'bg-consensus' },
  { tone: 'critical', swatch: 'bg-critical' },
]

const strategyText = (run: RecentRun): string =>
  run.strategy === undefined ? '—' : (strategyOf(run.strategy)?.label ?? run.strategy)

/** Why the history could not be read; a list the page cannot read is named as such. */
const historyFailure = (error: unknown): string =>
  error instanceof ApiError && error.kind === 'contract' && error.cause instanceof TypeError
    ? error.cause.message
    : failureText(error)

interface Metric {
  label: string
  value: (run: RecentRun) => number | undefined
  text: (value: number | undefined) => string
  /** Which way is better; neutral figures (the capital put in) are not judged. */
  better: 'higher' | 'lower' | 'neutral'
}

const METRICS: readonly Metric[] = [
  { label: '总收益率', value: (run) => run.totalReturnPct, text: pctText, better: 'higher' },
  {
    label: '最大回撤',
    value: (run) => run.maxDrawdownPct,
    text: (value) => (value === undefined ? '—' : `${formatNumber(value)}%`),
    better: 'lower',
  },
  {
    label: '夏普比率',
    value: (run) => run.sharpe,
    text: (value) => (value === undefined ? '—' : formatNumber(value)),
    better: 'higher',
  },
  { label: '初始资金', value: (run) => run.initialCash, text: usd, better: 'neutral' },
  { label: '最终资金', value: (run) => run.finalCash, text: usd, better: 'higher' },
]

function diffTone(metric: Metric, value: number | undefined, base: number | undefined): string {
  if (metric.better === 'neutral' || value === undefined || base === undefined || value === base) return 'text-text-3'
  const better = metric.better === 'higher' ? value > base : value < base
  return better ? 'text-up-fg' : 'text-down-fg'
}

/**
 * The compared runs side by side: each figure, and how each run differs from the first one (better
 * in the rising colour, worse in the falling one, never judged when either side is unknown); their
 * equity curves as returns on one chart.
 */
function RunCompare({ platform, runs }: { platform: Platform; runs: readonly RecentRun[] }): React.JSX.Element {
  const results = useQueries({ queries: runs.map((run) => executionQueries.run(platform, run.runId)) })
  const [base] = runs
  const series: ChartSeries[] = runs.flatMap((run, index): ChartSeries[] => {
    const equity = results[index]?.data?.equity ?? []
    const initial = run.initialCash ?? equity[0]?.equity
    if (initial === undefined || initial <= 0 || equity.length === 0) return []
    return [
      {
        id: run.runId,
        kind: 'line',
        tone: TONES[index]?.tone ?? 'brand',
        points: equity.map((point) => ({ at: point.at, value: (point.equity / initial - 1) * 100 })),
      },
    ]
  })
  return (
    <section aria-label="运行对比" className="flex flex-col gap-3">
      <h3 className="text-sm font-semibold text-text-1">
        运行对比：{runs.map((run) => short(run.runId)).join(' vs ')}
      </h3>
      <div className="overflow-x-auto">
        <table className="w-full text-sm tabular">
          <caption className="sr-only">运行对比</caption>
          <thead className="text-left text-xs text-text-3">
            <tr>
              <th scope="col" className="py-1 pr-4 font-normal">
                指标
              </th>
              {runs.map((run, index) => (
                <th key={run.runId} scope="col" className="py-1 pr-4 font-normal">
                  <span className="inline-flex items-center gap-1.5">
                    <span aria-hidden="true" className={`size-2 rounded-full ${TONES[index]?.swatch ?? 'bg-brand'}`} />
                    {short(run.runId)} · {strategyText(run)}
                  </span>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {METRICS.map((metric) => (
              <tr key={metric.label} className="border-t border-rule">
                <th scope="row" className="py-1.5 pr-4 text-left font-normal text-text-2">
                  {metric.label}
                </th>
                {runs.map((run, index) => {
                  const value = metric.value(run)
                  const baseValue = base === undefined ? undefined : metric.value(base)
                  return (
                    <td key={run.runId} className="py-1.5 pr-4 text-text-1">
                      {metric.text(value)}
                      {index > 0 && (
                        <span className={`ml-1.5 text-xs ${diffTone(metric, value, baseValue)}`}>
                          （较 {base === undefined ? '' : short(base.runId)} {diffText(value, baseValue)}）
                        </span>
                      )}
                    </td>
                  )
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {series.length > 0 && (
        <TimeSeriesChart
          label="对比运行的收益率曲线"
          summary={`${String(series.length)} 次运行的收益率（相对各自初始资金），按实际时间排列`}
          series={series}
          height={200}
          valueFormat={(value) => `${formatNumber(value)}%`}
        />
      )}
    </section>
  )
}

export interface RunHistoryProps {
  platform: Platform
  read: UseQueryResult<RecentRun[]>
  denied: boolean
  /** The run open in the result panel. */
  open: string | undefined
  compared: readonly string[]
  /** A run made in this page's lifetime, to point out in the list. */
  fresh: string | undefined
  onOpen: (runId: string) => void
  onCompare: (runIds: readonly string[]) => void
}

/**
 * The recent runs, newest first. Each can be opened (its result shows above and goes to the address)
 * and two to four can be compared. The backend answers an empty list when it cannot read the runs,
 * so an empty history says only that none was found.
 */
export function RunHistory({
  platform,
  read,
  denied,
  open,
  compared,
  fresh,
  onOpen,
  onCompare,
}: RunHistoryProps): React.JSX.Element {
  const wide = useMediaQuery('(min-width: 1024px)')
  const runs = denied ? undefined : read.data
  // Only runs in the list can be compared; a failed read compares nothing.
  const chosen = read.isError || runs === undefined ? [] : compared.filter((id) => runs.some((run) => run.runId === id))
  const comparedRuns = chosen.flatMap((id) => runs?.find((run) => run.runId === id) ?? [])
  const toggle = (runId: string, on: boolean): void => {
    onCompare(on ? [...chosen, runId] : chosen.filter((id) => id !== runId))
  }
  return (
    <Panel
      title="运行历史"
      question={`最近 20 次，可打开任一次，或勾选 2–${String(MAX_COMPARED)} 次对比`}
      tools={
        <Button size="sm" variant="ghost" disabled={read.isFetching || denied} onClick={() => void read.refetch()}>
          刷新
        </Button>
      }
    >
      {denied ? (
        <Notice tone="warning" title="当前账号无权查看回测历史">
          运行历史不会显示，也不能选择对比。
        </Notice>
      ) : runs === undefined ? (
        read.isError ? (
          <ErrorState title="回测历史读取失败" onRetry={() => void read.refetch()} retrying={read.isFetching}>
            {historyFailure(read.error)}
          </ErrorState>
        ) : (
          <p aria-busy="true" className="text-sm text-text-3">
            正在读取回测历史…
          </p>
        )
      ) : (
        <div className="flex flex-col gap-4">
          {read.isError && (
            <p className="text-xs text-warning-fg">
              最近一次刷新失败（{failureText(read.error)}），显示的是之前读到的历史，暂不能对比。
            </p>
          )}
          {!wide ? (
            runs.length === 0 ? (
              <p className="text-sm text-text-3">未查到回测运行；完成一次回测后会出现在这里。</p>
            ) : (
              <ul aria-label="回测历史" className="flex flex-col gap-2">
                {runs.map((run) => (
                  <li
                    key={run.runId}
                    aria-current={run.runId === open ? 'true' : undefined}
                    className="flex flex-col gap-1.5 rounded-control border border-rule bg-ink-1 p-3 aria-[current=true]:border-brand"
                  >
                    <span className="flex flex-wrap items-center justify-between gap-2">
                      <label className="inline-flex items-center gap-2 font-medium text-text-1">
                        <input
                          type="checkbox"
                          aria-label={`对比运行 ${run.runId}`}
                          checked={chosen.includes(run.runId)}
                          disabled={read.isError || (!chosen.includes(run.runId) && chosen.length >= MAX_COMPARED)}
                          onChange={(event) => {
                            toggle(run.runId, event.target.checked)
                          }}
                        />
                        {strategyText(run)}
                      </label>
                      <span className="tabular">{pctText(run.totalReturnPct)}</span>
                    </span>
                    <span className="text-xs text-text-3">
                      {run.symbol ?? '—'} · {run.interval ?? '—'} · {timeText(run.startAt)} – {timeText(run.endAt)}
                      {run.runId === fresh ? ' · 刚完成' : ''}
                    </span>
                    <span className="flex justify-end">
                      <Button
                        size="sm"
                        variant="ghost"
                        aria-label={`${run.runId === open ? '已打开' : '打开'}运行 ${short(run.runId)}`}
                        disabled={run.runId === open}
                        onClick={() => {
                          onOpen(run.runId)
                        }}
                      >
                        {run.runId === open ? '已打开' : '打开'}
                      </Button>
                    </span>
                  </li>
                ))}
              </ul>
            )
          ) : (
            <Table
              caption="回测历史"
              rowKey={(run) => run.runId}
              selectedKey={open}
              rows={runs}
              empty={<p className="px-3.5 py-6 text-sm text-text-3">未查到回测运行；完成一次回测后会出现在这里。</p>}
              columns={[
                {
                  key: 'compare',
                  header: <span className="sr-only">对比</span>,
                  render: (run) => (
                    <input
                      type="checkbox"
                      aria-label={`对比运行 ${run.runId}`}
                      checked={chosen.includes(run.runId)}
                      disabled={read.isError || (!chosen.includes(run.runId) && chosen.length >= MAX_COMPARED)}
                      onChange={(event) => {
                        toggle(run.runId, event.target.checked)
                      }}
                    />
                  ),
                },
                {
                  key: 'strategy',
                  header: '策略',
                  render: (run) => (
                    <span className="inline-flex items-center gap-1.5">
                      {strategyText(run)}
                      {run.runId === fresh && <span className="text-xs text-brand">刚完成</span>}
                    </span>
                  ),
                },
                {
                  key: 'symbol',
                  header: '交易对 · 周期',
                  render: (run) => `${run.symbol ?? '—'} · ${run.interval ?? '—'}`,
                },
                { key: 'window', header: '区间', render: (run) => `${timeText(run.startAt)} – ${timeText(run.endAt)}` },
                { key: 'return', header: '总收益', align: 'end', render: (run) => pctText(run.totalReturnPct) },
                {
                  key: 'drawdown',
                  header: '最大回撤',
                  align: 'end',
                  render: (run) => (run.maxDrawdownPct === undefined ? '—' : `${formatNumber(run.maxDrawdownPct)}%`),
                },
                {
                  key: 'sharpe',
                  header: 'Sharpe',
                  align: 'end',
                  render: (run) => (run.sharpe === undefined ? '—' : formatNumber(run.sharpe)),
                },
                { key: 'status', header: '状态', render: (run) => (run.completed ? '完成' : (run.status ?? '未知')) },
                { key: 'created', header: '创建时间', render: (run) => timeText(run.createdAt) },
                {
                  key: 'open',
                  header: <span className="sr-only">打开</span>,
                  render: (run) => (
                    <Button
                      size="sm"
                      variant="ghost"
                      aria-label={`${run.runId === open ? '已打开' : '打开'}运行 ${short(run.runId)}`}
                      disabled={run.runId === open}
                      onClick={() => {
                        onOpen(run.runId)
                      }}
                    >
                      {run.runId === open ? '已打开' : '打开'}
                    </Button>
                  ),
                },
              ]}
            />
          )}
          {comparedRuns.length >= 2 ? (
            <RunCompare platform={platform} runs={comparedRuns} />
          ) : comparedRuns.length === 1 ? (
            <p className="text-xs text-text-3">再勾选至少一次运行即可对比。</p>
          ) : null}
        </div>
      )}
    </Panel>
  )
}
