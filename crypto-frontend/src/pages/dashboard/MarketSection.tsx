import {
  COINS,
  exchangeOf,
  quoteReferenceLabel,
  type Candle,
  type CandleInterval,
  type FusedQuote,
  type Ticker,
} from '@/domains/market'
import { READABLE_CANDLES, TimeSeriesChart, type ChartSeries } from '@/shared/charts'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import { SegmentedControl, ToleranceBand, type BandReading } from '@/shared/ui'

type Coin = (typeof COINS)[number]

/** Price digits: USDT markets quote to the cent; only a coin worth less than a dollar needs more. */
const digitsFor = (price: number): number => (price >= 1 ? 2 : 5)

const changeTone = (change: number): string =>
  formatSigned(change, 2) === formatSigned(0, 2) ? 'text-text-2' : change > 0 ? 'text-up-fg' : 'text-down-fg'

function bandOf(quote: FusedQuote): BandReading[] {
  return quote.sources.map((source) => ({
    name: exchangeOf(source.name).label,
    offset: source.offsetBps,
    state: source.state === 'adopted' ? 'consensus' : 'drift',
  }))
}

/** One headline coin: its fused price, the day's change and where each exchange sits around it. */
function CoinReading({
  coin,
  quote,
  failed,
  unavailable,
  change24h,
}: {
  coin: Coin
  quote: FusedQuote | undefined
  failed: boolean
  unavailable: boolean
  /** From the market list; pushes and the fused snapshot carry no 24-hour change. */
  change24h: number | undefined
}): React.JSX.Element {
  const adopted = quote?.sources.filter((source) => source.state === 'adopted').length ?? 0
  return (
    <article aria-label={`${coin.base} 融合行情`} className="flex min-w-0 flex-col gap-3">
      <header className="flex items-center gap-3">
        <img src={coin.mark} alt="" className="size-9" />
        <p className="text-sm text-text-2">
          <span className="font-semibold text-text-1">{coin.name}</span> {coin.base} / USDT
        </p>
      </header>
      {quote === undefined ? (
        <p className="text-lg font-semibold text-text-3">
          {failed ? '报价暂不可用' : unavailable ? '暂无合格报价' : '读取中…'}
        </p>
      ) : (
        <>
          {quoteReferenceLabel(quote) !== undefined && (
            <p className="text-xs text-warning-fg">{quoteReferenceLabel(quote)}</p>
          )}
          <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1">
            <p className="text-readout leading-none font-normal tracking-tight text-text-1 tabular">
              {formatNumber(quote.price, digitsFor(quote.price))}
            </p>
            {change24h === undefined ? (
              <p className="text-sm text-text-3">24 小时涨跌未知</p>
            ) : (
              <p className={`text-md font-semibold tabular ${changeTone(change24h)}`}>
                {formatSigned(change24h, 2)}% <span className="text-xs font-normal text-text-3">24 小时</span>
              </p>
            )}
          </div>
          <div className="flex flex-col gap-1.5">
            <ToleranceBand
              readings={bandOf(quote)}
              unit="bp"
              width={360}
              label={`${coin.base} 各交易所相对融合价的偏离：${String(adopted)} 个采纳，${String(quote.sources.length - adopted)} 个降权，${String(quote.excluded.length)} 个隔离`}
            />
            <p className="text-xs text-text-3">
              {quote.sources.length} 个交易所参与融合
              {quote.excluded.length > 0 && (
                <span className="text-critical-fg">，{quote.excluded.length} 个已隔离</span>
              )}
            </p>
          </div>
        </>
      )}
    </article>
  )
}

const INTERVALS: readonly { value: CandleInterval; label: string }[] = [
  { value: '1m', label: '1 分钟' },
  { value: '5m', label: '5 分钟' },
  { value: '1h', label: '1 小时' },
  { value: '1d', label: '1 天' },
]

export interface MarketSectionProps {
  tickers: readonly Ticker[] | undefined
  btc: { quote: FusedQuote | undefined; failed: boolean; unavailable: boolean }
  eth: { quote: FusedQuote | undefined; failed: boolean; unavailable: boolean }
  symbol: string
  onSymbol: (symbol: string) => void
  interval: CandleInterval
  onInterval: (interval: CandleInterval) => void
  candles: Candle[] | undefined
  candlesFailed: boolean
}

/** The main panel: the two coins that move the market, live, and the price of the chosen coin. */
export function MarketSection({
  tickers,
  btc,
  eth,
  symbol,
  onSymbol,
  interval,
  onInterval,
  candles,
  candlesFailed,
}: MarketSectionProps): React.JSX.Element {
  const [bitcoin, ether] = COINS
  const coin = COINS.find((each) => each.symbol === symbol) ?? bitcoin
  const series: ChartSeries[] =
    candles === undefined || candles.length === 0
      ? []
      : [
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
        ]
  const latest = candles?.at(-1)
  return (
    <section aria-labelledby="dashboard-market" className="flex flex-col gap-6 rounded-panel bg-ink-1 p-6 shadow-panel">
      <h2 id="dashboard-market" className="sr-only">
        融合行情
      </h2>
      <div className="grid grid-cols-1 gap-6 md:grid-cols-2">
        <CoinReading
          coin={bitcoin}
          quote={btc.quote}
          failed={btc.failed}
          unavailable={btc.unavailable}
          change24h={tickers?.find((each) => each.symbol === bitcoin.symbol)?.change24h}
        />
        <CoinReading
          coin={ether}
          quote={eth.quote}
          failed={eth.failed}
          unavailable={eth.unavailable}
          change24h={tickers?.find((each) => each.symbol === ether.symbol)?.change24h}
        />
      </div>
      <div className="flex flex-col gap-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h3 className="text-md font-semibold text-text-1">价格走势</h3>
          <div className="flex flex-wrap items-center gap-2">
            <SegmentedControl
              label="交易对"
              name="dashboard-symbol"
              value={coin.symbol}
              options={COINS.map((each) => ({ value: each.symbol, label: each.base }))}
              onChange={onSymbol}
            />
            <SegmentedControl
              label="K 线周期"
              name="dashboard-interval"
              value={interval}
              options={INTERVALS}
              onChange={onInterval}
            />
          </div>
        </div>
        {series.length === 0 ? (
          <p className="grid h-72 place-items-center rounded-panel bg-ink-0 text-sm text-text-3">
            {candlesFailed ? '价格走势暂不可用，稍后会自动重试' : candles === undefined ? '读取中…' : '该周期暂无 K 线'}
          </p>
        ) : (
          <>
            <TimeSeriesChart
              label={`${coin.base} 价格走势`}
              summary={
                latest === undefined
                  ? ''
                  : `${coin.base} 最近 ${String(candles?.length ?? 0)} 根 K 线，最新收盘 ${formatNumber(latest.close, digitsFor(latest.close))}`
              }
              series={series}
              height={288}
              interactive
              visibleBars={READABLE_CANDLES}
              valueFormat={(value) => formatNumber(value, digitsFor(value))}
            />
            {(candles?.length ?? 0) > READABLE_CANDLES && (
              <p className="text-xs text-text-3">先显示最近 {READABLE_CANDLES} 根，拖动可看更早的，滚轮或双指缩放</p>
            )}
          </>
        )}
      </div>
    </section>
  )
}
