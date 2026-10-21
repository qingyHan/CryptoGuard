import { useQueries, useQuery } from '@tanstack/react-query'
import { useMemo } from 'react'

import {
  analysisQueries,
  EVIDENCE_GRADE_TEXT,
  type Correlation,
  type ExchangeFlow,
  type Report,
} from '@/domains/analysis'
import { marketQueries } from '@/domains/market'
import { TimeSeriesChart, type ChartSeries, type ChartTone } from '@/shared/charts'
import { isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { KeyValueList, Tag } from '@/shared/ui'

import { countText, numberText, shareText, timeText, UNKNOWN, usdText } from './format'
import { ReadPanel } from './ReadPanel'

/** How many pairs the price comparison draws at most, each in a colour of its own. */
export const MAX_COMPARE = 4
const COMPARE_TONES: readonly ChartTone[] = ['brand', 'consensus', 'warning', 'critical']
const COMPARE_LEGEND: Readonly<Record<ChartTone, string>> = {
  brand: 'bg-brand',
  consensus: 'bg-consensus-fg',
  warning: 'bg-warning-fg',
  critical: 'bg-critical-fg',
  up: 'bg-up',
  down: 'bg-down',
}
/** Candles of the comparison: the last eight hours of minutes, read every two minutes. */
const COMPARE_CANDLES = 480
const COMPARE_REFRESH_MS = 120_000

/** One cell's colour: two hues for the sign, strength by the size of the coefficient. */
function cellClass(value: number | undefined): string {
  if (value === undefined) return 'bg-ink-2 text-text-3'
  const size = Math.abs(value)
  if (value >= 0)
    return size >= 0.8 ? 'bg-brand/40 text-text-1' : size >= 0.5 ? 'bg-brand/20 text-text-1' : 'bg-brand/8 text-text-2'
  return size >= 0.8
    ? 'bg-warning/40 text-text-1'
    : size >= 0.5
      ? 'bg-warning/20 text-text-1'
      : 'bg-warning/8 text-text-2'
}

function CorrelationView({ correlation }: { correlation: Correlation }): React.JSX.Element {
  const { labels, matrix } = correlation
  return (
    <div className="flex flex-col gap-2">
      <div className="overflow-x-auto">
        <table className="text-xs tabular">
          <caption className="sr-only">皮尔逊相关系数，24 小时</caption>
          <thead>
            <tr>
              <th scope="col">
                <span className="sr-only">交易对</span>
              </th>
              {labels.map((label) => (
                <th key={label} scope="col" className="px-2 py-1 font-medium text-text-2">
                  {label}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {labels.map((row, rowIndex) => (
              <tr key={row}>
                <th scope="row" className="px-2 py-1 text-left font-medium text-text-2">
                  {row}
                </th>
                {labels.map((column, columnIndex) => {
                  const value = matrix[rowIndex]?.[columnIndex]
                  return (
                    <td key={column} className={`min-w-14 px-2 py-1.5 text-center ${cellClass(value)}`}>
                      {value === undefined ? '—' : numberText(value)}
                    </td>
                  )
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="text-xs text-text-3">
        基于 24 小时价格变动的皮尔逊相关系数；蓝色为正相关、橙色为负相关，颜色越深相关越强（|r| ≥ 0.8 强，≥ 0.5 中）。
      </p>
    </div>
  )
}

function AnomaliesView({ report }: { report: Report }): React.JSX.Element {
  const { anomalies } = report
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap gap-2 text-xs text-text-2">
        <Tag>{anomalies.method ?? '方法未提供'}</Tag>
        <Tag>
          窗口 {anomalies.windowMinutes === undefined ? UNKNOWN : `${numberText(anomalies.windowMinutes, 0)} 分钟`}
        </Tag>
        <Tag tone={anomalies.total !== undefined && anomalies.total > 0 ? 'warning' : 'neutral'}>
          异常 {countText(anomalies.total)}
        </Tag>
      </p>
      {anomalies.price.length === 0 && anomalies.volume.length === 0 ? (
        <p className="text-sm text-text-3">窗口内没有检测到异常。</p>
      ) : (
        <ul className="flex flex-col gap-1 text-xs tabular">
          {anomalies.price.map((row) => (
            <li
              key={`p-${String(row.at)}-${row.kind ?? ''}`}
              className="flex flex-wrap gap-x-3 border-t border-rule pt-1"
            >
              <span>{timeText(row.at)}</span>
              <span className="text-text-1">{row.kind ?? '价格异常'}</span>
              <span>变化 {row.change ?? UNKNOWN}</span>
              <span>Z {numberText(row.zScore)}</span>
            </li>
          ))}
          {anomalies.volume.map((row) => (
            <li
              key={`v-${String(row.at)}-${row.kind ?? ''}`}
              className="flex flex-wrap gap-x-3 border-t border-rule pt-1"
            >
              <span>{timeText(row.at)}</span>
              <span className="text-text-1">{row.kind ?? '成交量异常'}</span>
              <span>成交量 {numberText(row.volume)}</span>
              <span>均值 {numberText(row.average)}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

/** Each pair against its own first close, in percent, each on its own timestamps. */
function CompareView({ platform, symbols }: { platform: Platform; symbols: readonly string[] }): React.JSX.Element {
  const reads = useQueries({
    queries: symbols.map((symbol) => ({
      ...marketQueries.candles(platform, symbol, COMPARE_CANDLES, '1m'),
      refetchInterval: COMPARE_REFRESH_MS,
    })),
  })
  const series = useMemo(
    (): ChartSeries[] =>
      symbols.flatMap((symbol, index): ChartSeries[] => {
        const candles = reads[index]?.data ?? []
        const base = candles[0]?.close
        if (base === undefined || base <= 0) return []
        return [
          {
            id: symbol,
            kind: 'line',
            tone: COMPARE_TONES[index] ?? 'brand',
            points: candles.map((candle) => ({ at: candle.openTime, value: (candle.close / base - 1) * 100 })),
          },
        ]
      }),
    [symbols, reads],
  )
  const states = symbols.map((symbol, index) => {
    const read = reads[index]
    if (read === undefined || read.isPending) return `${symbol}：正在读取`
    if (read.isError) return `${symbol}：${isAccessDenied(read.error) ? '无访问权限' : '读取失败'}`
    return read.data.length === 0 ? `${symbol}：暂无行情` : undefined
  })
  const notes = states.filter((state): state is string => state !== undefined)
  return (
    <div className="flex flex-col gap-2">
      <ul className="flex flex-wrap gap-3 text-xs text-text-2">
        {symbols.map((symbol, index) => (
          <li key={symbol} className="flex items-center gap-1.5">
            <span aria-hidden="true" className={`h-0.5 w-4 ${COMPARE_LEGEND[COMPARE_TONES[index] ?? 'brand']}`} />
            {symbol}
          </li>
        ))}
      </ul>
      {notes.length > 0 && <output className="text-xs text-warning-fg">{notes.join('；')}</output>}
      <TimeSeriesChart
        label="多币种走势对比"
        summary={`${symbols.join('、')} 相对各自首个收盘价的涨跌，单位为百分比`}
        series={series}
        height={200}
        valueFormat={(value) => `${numberText(value)}%`}
      />
    </div>
  )
}

function FlowView({ flow }: { flow: ExchangeFlow }): React.JSX.Element {
  const net = flow.netflowUsd
  return (
    <div className="flex flex-col gap-3">
      <p className="flex flex-wrap gap-2 text-xs">
        <Tag tone={flow.status === 'READY' ? 'ok' : 'neutral'}>{flow.status ?? '状态未提供'}</Tag>
        <Tag tone={flow.evidenceGrade === 'STRONG' ? 'ok' : flow.evidenceGrade === 'MODERATE' ? 'warning' : 'neutral'}>
          证据{' '}
          {flow.evidenceGrade === undefined ? UNKNOWN : (EVIDENCE_GRADE_TEXT[flow.evidenceGrade] ?? flow.evidenceGrade)}
        </Tag>
        <Tag>{flow.recentHours === undefined ? UNKNOWN : `${numberText(flow.recentHours, 0)} 小时`}</Tag>
      </p>
      <KeyValueList
        items={[
          {
            key: '净流向',
            value: (
              <span className={net === undefined || net === 0 ? '' : net > 0 ? 'text-down-fg' : 'text-up-fg'}>
                {usdText(net, true)}
                {net !== undefined && net !== 0 && (net > 0 ? '（净流入交易所，潜在卖压）' : '（净流出交易所）')}
              </span>
            ),
          },
          { key: '流入 / 流出', value: `${usdText(flow.inflowUsd)} / ${usdText(flow.outflowUsd)}` },
          { key: '巨鲸转账', value: countText(flow.whaleCount) },
          { key: '转账笔数', value: countText(flow.transferCount) },
          { key: '最新信号', value: flow.latestSignal ?? UNKNOWN },
          { key: '标签覆盖', value: shareText(flow.labelCoverage) },
          { key: '证据评分', value: numberText(flow.evidenceScore) },
        ]}
      />
      {flow.evidenceReasons.length > 0 && (
        <p className="text-xs text-text-3">证据不足的原因：{flow.evidenceReasons.join('、')}</p>
      )}
      {flow.windows.length === 0 ? (
        <p className="text-sm text-text-3">当前观察窗口没有形成链上流向证据。</p>
      ) : (
        <table className="w-full text-xs tabular">
          <thead className="text-left text-text-3">
            <tr>
              <th className="py-1 font-normal">窗口</th>
              <th className="py-1 font-normal">信号</th>
              <th className="py-1 text-right font-normal">净流向</th>
              <th className="py-1 font-normal">主链</th>
              <th className="py-1 text-right font-normal">置信度</th>
            </tr>
          </thead>
          <tbody>
            {flow.windows.slice(0, 12).map((row, index) => (
              <tr key={`${String(row.start)}-${String(index)}`} className="border-t border-rule">
                <td className="py-1">{timeText(row.start)}</td>
                <td className="py-1">{row.signal ?? UNKNOWN}</td>
                <td className="py-1 text-right">{usdText(row.netflowUsd, true)}</td>
                <td className="py-1">{row.chain ?? '—'}</td>
                <td className="py-1 text-right">{shareText(row.confidence)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <p className="text-xs text-text-3">来源：{flow.source ?? UNKNOWN}</p>
    </div>
  )
}

export interface ContextSectionProps {
  platform: Platform
  symbol: string
  /** The pairs correlated: the reader's watchlist with the page's pair, at most 20. */
  correlated: readonly string[]
  /** The pairs whose prices are compared, at most MAX_COMPARE. */
  compare: readonly string[]
  report: Report | undefined
}

/** The market around the pair; read only once the reader opens it. */
export function ContextSection({
  platform,
  symbol,
  correlated,
  compare,
  report,
}: ContextSectionProps): React.JSX.Element {
  const correlation = useQuery({
    ...analysisQueries.correlation(platform, correlated),
    enabled: correlated.length >= 2,
  })
  const flow = useQuery(analysisQueries.exchangeFlow(platform, symbol))
  return (
    <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
      {correlated.length >= 2 ? (
        <ReadPanel id="analysis-correlation" title="相关性矩阵" read={correlation} subject="相关性">
          {(data) => <CorrelationView correlation={data} />}
        </ReadPanel>
      ) : (
        <p className="text-sm text-text-3">自选里至少要有两个交易对才能计算相关性。</p>
      )}
      <ReadPanel id="analysis-flow" title="链上交易所流向" read={flow} subject="链上流向">
        {(data) => <FlowView flow={data} />}
      </ReadPanel>
      <section
        aria-label="多币种走势对比"
        className="flex flex-col gap-2 rounded-panel bg-ink-1 p-5 shadow-panel xl:col-span-2"
      >
        <h3 className="text-md font-semibold text-text-1">多币种走势对比（1 分钟，近 8 小时）</h3>
        {compare.length === 0 ? (
          <output className="text-sm text-text-3">请选择需要对比的币种。</output>
        ) : (
          <CompareView platform={platform} symbols={compare.slice(0, MAX_COMPARE)} />
        )}
      </section>
      {report !== undefined && (
        <section
          aria-label="异常检测"
          className="flex flex-col gap-2 rounded-panel bg-ink-1 p-5 shadow-panel xl:col-span-2"
        >
          <h3 className="text-md font-semibold text-text-1">异常检测</h3>
          <AnomaliesView report={report} />
        </section>
      )}
    </div>
  )
}
