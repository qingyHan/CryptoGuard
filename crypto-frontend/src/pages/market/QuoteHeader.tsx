import {
  partsOf,
  quoteReferenceLabel,
  withPush,
  type FusedQuote,
  type QuoteOrigin,
  type SourceComparison,
  type Ticker,
} from '@/domains/market'
import { useNow } from '@/shared/lib/clock'
import { formatAge, formatNumber, formatPercent, formatSigned } from '@/shared/lib/format'

import { changeTone, digitsFor, formatAmount } from './figures'
import { PairMark } from './WatchList'

/** What the headline price is: only a fused snapshot is called the fused price. */
const ORIGIN_TEXT: Readonly<Record<QuoteOrigin, string>> = {
  fused: '融合价',
  'single-source': '单源快照价',
  historical: '历史 K 线价',
  unknown: '报价（来源未知）',
}

const NONE = '—'

function Figure({ label, value }: { label: string; value: string }): React.JSX.Element {
  return (
    <div className="flex min-w-0 flex-col gap-0.5">
      <dt className="text-xs text-text-3">{label}</dt>
      <dd className="text-sm font-medium text-text-1 tabular">{value}</dd>
    </div>
  )
}

export interface QuoteHeaderProps {
  symbol: string
  quote: FusedQuote | undefined
  /** No quote could be read at all. */
  quoteFailed: boolean
  quoteUnavailable: boolean
  ticker: Ticker | undefined
  comparison: SourceComparison | undefined
}

/**
 * The current pair at a glance: its headline price and what it is, the day's change and range, how far
 * apart the sources are, and how much the fusion trusts itself. Anything unknown reads as a dash, never 0.
 */
export function QuoteHeader({
  symbol,
  quote,
  quoteFailed,
  quoteUnavailable,
  ticker,
  comparison,
}: QuoteHeaderProps): React.JSX.Element {
  const now = useNow()
  const { base, quote: currency } = partsOf(symbol)
  const day = ticker === undefined ? undefined : withPush(ticker, quote)
  const change = day?.change24h
  const recent = quote?.change5m
  const detail = quote?.detail
  const amount = (value: number | undefined, unit: string): string =>
    value === undefined ? NONE : `${formatAmount(value)} ${unit}`
  const price = (value: number | undefined): string =>
    value === undefined ? NONE : formatNumber(value, digitsFor(value))
  const spread = comparison?.spread
  return (
    <section
      aria-labelledby="market-quote"
      className="flex flex-col gap-3 rounded-panel bg-ink-1 px-6 py-4 shadow-panel"
    >
      <div className="flex flex-wrap items-center gap-4">
        <PairMark symbol={symbol} size="lg" />
        <h2 id="market-quote" className="text-lg font-semibold text-text-1">
          {base} <span className="font-normal text-text-3">/ {currency}</span>
        </h2>
      </div>
      {quote === undefined ? (
        <p className="text-lg font-semibold text-text-3">
          {quoteFailed ? '报价暂不可用，稍后会自动重试' : quoteUnavailable ? '当前暂无合格报价' : '读取中…'}
        </p>
      ) : (
        <div className="flex flex-wrap items-end gap-x-6 gap-y-2">
          <div className="flex flex-col gap-1">
            <p className="text-xs text-text-3">{ORIGIN_TEXT[detail?.origin ?? 'unknown']}</p>
            {quoteReferenceLabel(quote) !== undefined && (
              <p className="text-xs text-warning-fg">{quoteReferenceLabel(quote)}</p>
            )}
            <p className="text-readout leading-none font-normal tracking-tight text-text-1 tabular">
              {formatNumber(quote.price, digitsFor(quote.price))}
            </p>
          </div>
          <p className={`text-md font-semibold tabular ${change === undefined ? 'text-text-3' : changeTone(change)}`}>
            {change === undefined ? '--' : `${formatSigned(change, 2)}%`}{' '}
            <span className="text-xs font-normal text-text-3">24 小时</span>
          </p>
          {recent !== undefined && (
            <p className={`text-sm tabular ${changeTone(recent)}`}>
              {formatSigned(recent, 2)}% <span className="text-xs text-text-3">近 5 分钟</span>
            </p>
          )}
          <p className="text-xs text-text-3 tabular">
            {quote.at === undefined ? '快照时间未知' : `快照 ${formatAge(quote.at, now)}`}
          </p>
        </div>
      )}
      <dl className="grid grid-cols-2 gap-x-6 gap-y-4 sm:grid-cols-4 xl:grid-cols-7">
        <Figure label="24 小时最高" value={price(day?.high24h)} />
        <Figure label="24 小时最低" value={price(day?.low24h)} />
        <Figure label={`成交量（${base}）`} value={amount(day?.volume24h, base)} />
        <Figure label={`成交额（${currency}）`} value={amount(day?.quoteVolume24h, currency)} />
        <Figure
          label="各源价差"
          value={
            spread === undefined
              ? NONE
              : `${formatNumber(spread.absolute, digitsFor(spread.absolute))}（${spread.percent.toFixed(3)}%）`
          }
        />
        <Figure label="融合置信度" value={detail?.confidence === undefined ? NONE : formatPercent(detail.confidence)} />
        <Figure
          label="有报价的来源"
          value={
            detail?.pricedSources === undefined || detail.selectedSources === undefined
              ? NONE
              : `${String(detail.pricedSources)} / ${String(detail.selectedSources)}`
          }
        />
      </dl>
    </section>
  )
}
