import { partsOf, type FundingHistory, type FundingSnapshot } from '@/domains/market'
import { TimeSeriesChart, type ChartSeries } from '@/shared/charts'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import { Button, Caveat } from '@/shared/ui'

import { changeTone } from './figures'
import type { View } from '@/shared/lib/errors'

const NONE = '—'

const SETTLEMENT = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

/** A fraction as a percentage with `digits`; a real zero stays a zero, a missing value is a dash. */
const percent = (fraction: number | undefined, digits: number): string =>
  fraction === undefined ? NONE : `${formatSigned(fraction * 100, digits)}%`

const toneOf = (fraction: number | undefined): string =>
  fraction === undefined ? 'text-text-3' : changeTone(fraction * 100)

function Figure({
  label,
  value,
  tone,
  note,
}: {
  label: string
  value: string
  tone: string
  note: string
}): React.JSX.Element {
  return (
    <div className="flex min-w-0 flex-col gap-1">
      <dt className="text-xs text-text-3">{label}</dt>
      <dd className={`text-lg font-semibold tabular ${tone}`}>{value}</dd>
      <dd className="text-xs text-text-3">{note}</dd>
    </div>
  )
}

function Figures({ latest }: { latest: FundingSnapshot }): React.JSX.Element {
  const prices =
    latest.markPrice === undefined || latest.indexPrice === undefined
      ? `${NONE} / ${NONE}`
      : `${formatNumber(latest.markPrice, 4)} / ${formatNumber(latest.indexPrice, 4)}`
  const where = [latest.exchange, latest.source].filter((part) => part !== undefined).join(' · ')
  return (
    <dl className="grid grid-cols-2 gap-x-6 gap-y-4 lg:grid-cols-4">
      <Figure
        label="当前费率"
        value={percent(latest.rate, 4)}
        tone={toneOf(latest.rate)}
        note={latest.intervalHours === undefined ? '结算间隔未知' : `每 ${String(latest.intervalHours)} 小时`}
      />
      <Figure
        label="年化折算"
        value={percent(latest.annualized, 2)}
        tone={toneOf(latest.annualized)}
        note="简单年化，不代表收益"
      />
      <Figure
        label="期现基差"
        value={percent(latest.basisRate, 3)}
        tone={toneOf(latest.basisRate)}
        note={`标记价 / 指数价 ${prices}`}
      />
      <Figure
        label="下次结算"
        value={latest.nextFundingAt === undefined ? NONE : SETTLEMENT.format(latest.nextFundingAt)}
        tone="text-text-1"
        note={where === '' ? '来源未知' : where}
      />
    </dl>
  )
}

const formatRate = (value: number): string => `${value.toFixed(4)}%`

function seriesOf(history: readonly FundingSnapshot[] | undefined): ChartSeries[] {
  if (history === undefined || history.length < 2) return []
  const points = (pick: (fact: FundingSnapshot) => number | undefined) =>
    history.flatMap((fact) => {
      if (fact.bucketAt === undefined) return []
      const value = pick(fact)
      return [{ at: fact.bucketAt, value: value === undefined ? undefined : value * 100 }]
    })
  return [
    { id: 'rate', kind: 'line', tone: 'brand', points: points((fact) => fact.rate) },
    { id: 'basis', kind: 'line', tone: 'warning', points: points((fact) => fact.basisRate) },
  ]
}

export interface FundingSectionProps {
  symbol: string
  funding: View<FundingHistory>
  onRetry: () => void
}

/**
 * The perpetual's funding and its gap to spot, for judging crowding and carry risk: the latest hourly
 * fact, and the funding and basis rates over the last thirty days. Only Binance perpetuals are observed.
 */
export function FundingSection({ symbol, funding, onRetry }: FundingSectionProps): React.JSX.Element {
  const { base } = partsOf(symbol)
  const data = funding.data
  const series = seriesOf(data?.history)
  return (
    <section aria-labelledby="market-funding" className="flex flex-col gap-5 rounded-panel bg-ink-1 p-6 shadow-panel">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="market-funding" className="text-md font-semibold text-text-1">
          资金费率与期现基差
        </h2>
        {data !== undefined && (
          <span className="rounded-control bg-ink-2 px-2 py-0.5 text-xs text-text-2">
            {data.provenance === 'observed' ? '已观测小时事实' : '暂无样本'}
          </span>
        )}
      </div>
      {data === undefined ? (
        funding.failed ? (
          <div className="flex flex-wrap items-center justify-between gap-3">
            <p className="text-sm text-text-2">
              {funding.denied ? '无权读取资金费率。' : '资金费率数据加载失败，可以稍后重试。'}
            </p>
            {!funding.denied && (
              <Button variant="secondary" onClick={onRetry}>
                重试
              </Button>
            )}
          </div>
        ) : (
          <p className="text-sm text-text-3">读取中…</p>
        )
      ) : data.latest === undefined ? (
        <p className="text-sm text-text-3">暂无已观测资金费率样本：后端还没有 {base} 永续合约的小时事实。</p>
      ) : (
        <>
          <Figures latest={data.latest} />
          {series.length > 0 && (
            <TimeSeriesChart
              label={`${base} 资金费率与基差率走势`}
              summary={`${base} 最近 ${String(data.history.length)} 个小时的资金费率与期现基差率，单位为百分比`}
              series={series}
              height={200}
              valueFormat={formatRate}
            />
          )}
          <p className="text-xs text-text-3">
            数据来自后端小时事实，共 {data.count} 个样本；资金费率、基差和年化仅用于风险研判，不构成收益承诺。
            {data.history.length >= 2 && ' 蓝线为资金费率，橙线为基差率。'}
          </p>
          {funding.failed && <Caveat>资金费率刷新失败，显示的是上次读到的数据。</Caveat>}
        </>
      )}
    </section>
  )
}
