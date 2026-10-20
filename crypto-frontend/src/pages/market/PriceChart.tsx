import { partsOf, type Candle, type CandleInterval, type FusedQuote } from '@/domains/market'
import { TimeSeriesChart, type ChartSeries } from '@/shared/charts'
import { formatNumber } from '@/shared/lib/format'
import { SegmentedControl } from '@/shared/ui'

import { digitsFor } from './figures'
import type { View } from './use-market'

const INTERVALS: readonly { value: CandleInterval; label: string; ms: number }[] = [
  { value: '1m', label: '1 分钟', ms: 60_000 },
  { value: '5m', label: '5 分钟', ms: 300_000 },
  { value: '15m', label: '15 分钟', ms: 900_000 },
  { value: '1h', label: '1 小时', ms: 3_600_000 },
  { value: '4h', label: '4 小时', ms: 14_400_000 },
  { value: '1d', label: '1 天', ms: 86_400_000 },
]

/**
 * The candles with the forming one brought up to the latest quote: a quote that falls within the last
 * candle moves its close and stretches its range. A quote past it waits for the next read, which brings
 * the new candle.
 */
function withLatestQuote(candles: readonly Candle[], quote: FusedQuote | undefined, intervalMs: number): Candle[] {
  const last = candles.at(-1)
  if (last === undefined || quote?.at === undefined) return [...candles]
  if (quote.at < last.openTime || quote.at >= last.openTime + intervalMs) return [...candles]
  const forming: Candle = {
    ...last,
    close: quote.price,
    high: Math.max(last.high, quote.price),
    low: Math.min(last.low, quote.price),
  }
  return [...candles.slice(0, -1), forming]
}

function seriesOf(candles: readonly Candle[]): ChartSeries[] {
  if (candles.length === 0) return []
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
    },
    ...(withVolume.length === 0 ? [] : [{ id: 'volume', kind: 'volume', points: withVolume } as const]),
  ]
}

export interface PriceChartProps {
  symbol: string
  interval: CandleInterval
  onInterval: (interval: CandleInterval) => void
  candles: View<Candle[]>
  quote: FusedQuote | undefined
}

/** The pair's candles and volume at the chosen interval; the reader can drag and zoom back in time. */
export function PriceChart({ symbol, interval, onInterval, candles, quote }: PriceChartProps): React.JSX.Element {
  const intervalMs = INTERVALS.find((option) => option.value === interval)?.ms ?? 3_600_000
  const shown = candles.data === undefined ? undefined : withLatestQuote(candles.data, quote, intervalMs)
  const series = shown === undefined ? [] : seriesOf(shown)
  const latest = shown?.at(-1)
  const { base } = partsOf(symbol)
  const label = INTERVALS.find((option) => option.value === interval)?.label ?? interval
  return (
    <section aria-labelledby="market-chart" className="flex flex-col gap-4 rounded-panel bg-ink-1 p-6 shadow-panel">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="market-chart" className="text-md font-semibold text-text-1">
          K 线
        </h2>
        <SegmentedControl
          label="K 线周期"
          name="market-interval"
          value={interval}
          options={INTERVALS.map(({ value, label: text }) => ({ value, label: text }))}
          onChange={onInterval}
        />
      </div>
      {series.length === 0 ? (
        <p className="grid h-[420px] place-items-center rounded-panel bg-ink-0 text-sm text-text-3">
          {candles.denied
            ? '无权读取 K 线'
            : candles.failed
              ? 'K 线暂不可用，稍后会自动重试'
              : shown === undefined
                ? '读取中…'
                : '该周期暂无 K 线'}
        </p>
      ) : (
        <>
          <TimeSeriesChart
            label={`${base} ${label} K 线`}
            summary={
              latest === undefined
                ? ''
                : `${base} 最近 ${String(shown?.length ?? 0)} 根 ${label} K 线，最新收盘 ${formatNumber(latest.close, digitsFor(latest.close))}`
            }
            series={series}
            height={420}
            interactive
            valueFormat={(value) => formatNumber(value, digitsFor(value))}
          />
          {candles.failed && <p className="text-xs text-warning-fg">K 线刷新失败，显示的是上次读到的 K 线。</p>}
        </>
      )}
    </section>
  )
}
