import {
  candleContaining,
  INTERVAL_MS,
  partsOf,
  type Candle,
  type CandleInterval,
  type FusedQuote,
} from '@/domains/market'
import { servesSignals, type PivotLevels } from '@/domains/analysis'
import {
  READABLE_CANDLES,
  TimeSeriesChart,
  type ChartMarker,
  type ChartPriceLine,
  type ChartSeries,
} from '@/shared/charts'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, SegmentedControl, Switch } from '@/shared/ui'

import { digitsFor } from './figures'
import { levelLines, momentMarker, placeSignals, signalMarkers } from './overlays'
import { useChartReads, type ChartReads } from './use-chart'

const INTERVALS: readonly { value: CandleInterval; label: string }[] = [
  { value: '1m', label: '1 分钟' },
  { value: '5m', label: '5 分钟' },
  { value: '15m', label: '15 分钟' },
  { value: '1h', label: '1 小时' },
  { value: '4h', label: '4 小时' },
  { value: '1d', label: '1 天' },
]

const labelOf = (interval: string): string => INTERVALS.find((option) => option.value === interval)?.label ?? interval
const formatPrice = (value: number): string => formatNumber(value, digitsFor(value))

const MOMENT = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

/**
 * The price of a live quote that falls within the forming candle's span; undefined when the chart is
 * viewing a past window, the quote is absent or withdrawn, or the quote belongs to another candle.
 */
function formingPriceOf(
  candles: readonly Candle[] | undefined,
  quote: FusedQuote | undefined,
  intervalMs: number,
  historical: boolean,
): number | undefined {
  if (candles === undefined || historical) return undefined
  const last = candles.at(-1)
  if (last === undefined || quote?.at === undefined || quote.availability !== 'AVAILABLE') return undefined
  if (quote.at < last.openTime || quote.at >= last.openTime + intervalMs) return undefined
  return quote.price
}

/**
 * The candles with the forming one brought up to `formingPrice`: a quote that falls within the last
 * candle moves its close and stretches its range. A quote past it waits for the next read, which brings
 * the new candle.
 */
function withLatestQuote(
  candles: readonly Candle[] | undefined,
  formingPrice: number | undefined,
): readonly Candle[] | undefined {
  if (candles === undefined || formingPrice === undefined) return candles
  const last = candles.at(-1)
  if (last === undefined) return candles
  const forming: Candle = {
    ...last,
    close: formingPrice,
    high: Math.max(last.high, formingPrice),
    low: Math.min(last.low, formingPrice),
  }
  return [...candles.slice(0, -1), forming]
}

function linesOf(historical: boolean, showLevels: boolean, levels: PivotLevels | undefined): readonly ChartPriceLine[] {
  return !historical && showLevels && levels !== undefined ? levelLines(levels) : []
}

function seriesOf(
  candles: readonly Candle[] | undefined,
  markers: readonly ChartMarker[],
  lines: readonly ChartPriceLine[],
): ChartSeries[] {
  if (candles === undefined || candles.length === 0) return []
  const withVolume = candles.flatMap((candle) =>
    candle.volume === undefined
      ? []
      : [{ at: candle.openTime, value: candle.volume, rising: candle.close >= candle.open }],
  )
  return [
    {
      id: 'candles',
      kind: 'candles',
      points: candles.map((candle) => ({
        at: candle.openTime,
        open: candle.open,
        high: candle.high,
        low: candle.low,
        close: candle.close,
      })),
      markers,
      lines,
    },
    ...(withVolume.length === 0 ? [] : [{ id: 'volume', kind: 'volume', points: withVolume } as const]),
  ]
}

/** Where the reader stands in a past window: loading, found, missed, empty or failed, with a way out. */
/** What pointed to a moment in the past: an alert and one of its evidence nodes, when known. */
export interface MomentPointer {
  alertId?: string | undefined
  evidenceNodeId?: string | undefined
  evidenceNodeType?: string | undefined
}

/** Where the moment came from, in words; nothing when the address does not say. */
function pointerText(pointer: MomentPointer | undefined): string | undefined {
  if (pointer?.alertId === undefined && pointer?.evidenceNodeId === undefined) return undefined
  const alert = pointer.alertId === undefined ? '' : `预警 ${pointer.alertId}`
  const node =
    pointer.evidenceNodeId === undefined
      ? ''
      : `证据 ${pointer.evidenceNodeId}${pointer.evidenceNodeType === undefined ? '' : `（${pointer.evidenceNodeType}）`}`
  return `定位自${[alert, node].filter((part) => part !== '').join(' · ')}`
}

function MomentBar({
  reads,
  found,
  pointer,
  onLatest,
}: {
  reads: ChartReads
  found: boolean
  pointer: MomentPointer | undefined
  onLatest: () => void
}): React.JSX.Element | null {
  const { window, candles } = reads
  if (window === undefined) return null
  const moment = MOMENT.format(window.at)
  const text = candles.failed
    ? '历史窗口加载失败，请重试或返回最新行情'
    : candles.data === undefined
      ? `正在加载历史窗口：${moment}`
      : candles.data.length === 0
        ? `历史窗口暂无数据：${moment}`
        : found
          ? `历史窗口 · 已定位 ${moment}`
          : `历史窗口 · 目标 ${moment} 无对应 K 线`
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 rounded-control bg-warning/15 px-4 py-2.5">
      <div className="flex flex-col gap-0.5">
        <output className="text-sm text-text-1">{text}</output>
        {pointerText(pointer) !== undefined && (
          <span className="text-xs break-all text-text-2">{pointerText(pointer)}</span>
        )}
      </div>
      <div className="flex gap-2">
        {candles.failed && (
          <Button variant="ghost" onClick={reads.retry}>
            重试
          </Button>
        )}
        <Button variant="secondary" onClick={onLatest}>
          返回最新行情
        </Button>
      </div>
    </div>
  )
}

export interface PriceChartProps {
  platform: Platform
  symbol: string
  interval: CandleInterval
  /** A moment in the past to open the chart at. */
  at: number | undefined
  /** What pointed to `at`, shown with it. */
  pointer?: MomentPointer | undefined
  onInterval: (interval: CandleInterval) => void
  onLatest: () => void
  quote: FusedQuote | undefined
}

interface PriceChartPanelProps {
  symbol: string
  interval: CandleInterval
  pointer: MomentPointer | undefined
  onInterval: (interval: CandleInterval) => void
  onLatest: () => void
  reads: ChartReads
  formingPrice: number | undefined
}

function PriceChartPanel({
  symbol,
  interval,
  pointer,
  onInterval,
  onLatest,
  reads,
  formingPrice,
}: PriceChartPanelProps): React.JSX.Element {
  const { show } = reads
  const historical = reads.window !== undefined
  const loaded = reads.candles.data
  const shown = withLatestQuote(loaded, formingPrice)
  const focused =
    reads.window === undefined || loaded === undefined ? undefined : candleContaining(loaded, reads.window.at, interval)
  const placed =
    historical || loaded === undefined || reads.signals.data === undefined
      ? []
      : placeSignals(reads.signals.data.signals, loaded, interval)
  const signalMarks = reads.shown.signals ? signalMarkers(placed) : []
  const momentMarks = focused === undefined ? [] : [momentMarker(focused.openTime)]
  const markers = historical ? momentMarks : signalMarks
  const lines = linesOf(historical, reads.shown.levels, reads.levels.data)
  const series = seriesOf(shown, markers, lines)
  const latest = shown?.at(-1)
  const latestSignal = placed.at(-1)?.signal
  const { base } = partsOf(symbol)
  const levelsKnown = reads.levels.data !== undefined && levelLines(reads.levels.data).length > 0
  const signalNote = !historical && signalMarks.length > 0 ? `，标出 ${String(signalMarks.length)} 个模型信号` : ''

  return (
    <section aria-labelledby="market-chart" className="flex flex-col gap-4 rounded-panel bg-ink-1 p-6 shadow-panel">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-3">
          <h2 id="market-chart" className="text-md font-semibold text-text-1">
            K 线
          </h2>
          {!historical && reads.shown.signals && latestSignal !== undefined && (
            <span
              className={`rounded-control px-2 py-0.5 text-xs font-semibold ${latestSignal.side === 'buy' ? 'bg-up/15 text-up-fg' : 'bg-down/15 text-down-fg'}`}
            >
              最近信号：{latestSignal.side === 'buy' ? '买入' : '卖出'}
            </span>
          )}
        </div>
        <div className="flex max-w-full min-w-0 flex-wrap items-center gap-4">
          <Switch
            label={`信号 (${String(placed.length)})`}
            showLabel
            checked={reads.shown.signals}
            disabled={historical}
            onChange={(next) => {
              show('signals', next)
            }}
          />
          <Switch
            label="支撑/压力"
            showLabel
            checked={reads.shown.levels}
            disabled={historical || !levelsKnown}
            onChange={(next) => {
              show('levels', next)
            }}
          />
          <SegmentedControl
            label="K 线周期"
            name="market-interval"
            value={interval}
            options={INTERVALS.map(({ value, label }) => ({ value, label }))}
            onChange={onInterval}
          />
        </div>
      </div>
      <MomentBar reads={reads} found={focused !== undefined} pointer={pointer} onLatest={onLatest} />
      {series.length === 0 ? (
        <p className="grid h-[420px] place-items-center rounded-panel bg-ink-0 text-sm text-text-3">
          {reads.candles.denied
            ? '无权读取 K 线'
            : reads.candles.failed
              ? historical
                ? '历史窗口暂不可用'
                : 'K 线暂不可用，稍后会自动重试'
              : shown === undefined
                ? '读取中…'
                : '该周期暂无 K 线'}
        </p>
      ) : (
        <TimeSeriesChart
          label={`${base} ${labelOf(interval)} K 线`}
          summary={
            latest === undefined
              ? ''
              : `${base} ${String(shown?.length ?? 0)} 根 ${labelOf(interval)} K 线，最新收盘 ${formatNumber(latest.close, digitsFor(latest.close))}${signalNote}`
          }
          series={series}
          height={420}
          interactive
          visibleBars={READABLE_CANDLES}
          valueFormat={formatPrice}
        />
      )}
      {!historical && (
        <ul className="flex flex-col gap-1 text-xs text-text-3">
          {reads.candles.failed && shown !== undefined && (
            <li className="text-warning-fg">K 线刷新失败，显示的是上次读到的 K 线。</li>
          )}
          {reads.shown.signals && !servesSignals(interval) && (
            <li>后端只提供 1 分钟至 1 小时周期的模型信号，{labelOf(interval)} 周期不标注信号。</li>
          )}
          {reads.shown.signals && reads.signals.failed && (
            <li>{reads.signals.denied ? '无权读取模型信号。' : '模型信号读取失败，稍后会自动重试。'}</li>
          )}
          {reads.shown.levels && levelsKnown && (
            <li>价位：经典 Pivot（PP、R1/R2、S1/S2），基于最近 {reads.levelHours} 小时的 1 分钟 K 线。</li>
          )}
          {reads.shown.levels && reads.levels.failed && (
            <li>{reads.levels.denied ? '无权读取价位。' : '价位读取失败，稍后会自动重试。'}</li>
          )}
        </ul>
      )}
    </section>
  )
}

/**
 * The pair's candles and volume at the chosen interval, with the model's signals and the pivot levels
 * on top; the reader can drag and zoom back in time. Sent to a moment in the past, it shows the candles
 * around it and marks the one that holds it.
 */
export function PriceChart({
  platform,
  symbol,
  interval,
  at,
  pointer,
  onInterval,
  onLatest,
  quote,
}: PriceChartProps): React.JSX.Element {
  const reads = useChartReads(platform, symbol, interval, at)
  const formingPrice = formingPriceOf(reads.candles.data, quote, INTERVAL_MS[interval], reads.window !== undefined)
  return (
    <PriceChartPanel
      symbol={symbol}
      interval={interval}
      pointer={pointer}
      onInterval={onInterval}
      onLatest={onLatest}
      reads={reads}
      formingPrice={formingPrice}
    />
  )
}
