import { COINS, movesOf, partsOf, usePushedQuote, useQuoteExpiry, withPush, type Ticker } from '@/domains/market'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import { Button } from '@/shared/ui'

import { changeTone, digitsFor } from './figures'

/** A pair's mark: the official one when the platform has it, otherwise its base currency's initial. */
export function PairMark({ symbol, size = 'md' }: { symbol: string; size?: 'md' | 'lg' }): React.JSX.Element {
  const mark = COINS.find((coin) => coin.symbol === symbol)?.mark
  const box = size === 'lg' ? 'size-10' : 'size-7'
  if (mark !== undefined) return <img src={mark} alt="" className={`${box} shrink-0`} />
  return (
    <span
      aria-hidden="true"
      className={`${box} grid shrink-0 place-items-center rounded-full bg-ink-2 text-xs font-bold text-text-2`}
    >
      {partsOf(symbol).base.charAt(0)}
    </span>
  )
}

/** One followed pair: its price kept current by pushes, and the day's change. */
function Row({
  symbol,
  ticker,
  current,
  listFailed,
  listPending,
  onSelect,
}: {
  symbol: string
  ticker: Ticker | undefined
  current: boolean
  listFailed: boolean
  listPending: boolean
  onSelect: (symbol: string) => void
}): React.JSX.Element {
  const pushed = usePushedQuote(symbol)
  const shown = useQuoteExpiry(ticker === undefined ? pushed : withPush(ticker, pushed))
  const price = shown?.price
  const change = ticker?.change24h
  const { base, quote } = partsOf(symbol)
  return (
    <li>
      <button
        type="button"
        aria-current={current ? 'true' : undefined}
        onClick={() => {
          onSelect(symbol)
        }}
        className="flex w-full items-center gap-3 rounded-control px-3 py-2.5 text-left transition-colors duration-150 ease-out hover:bg-ink-2 aria-[current=true]:bg-brand/10"
      >
        <PairMark symbol={symbol} />
        <span className="flex min-w-0 flex-1 flex-col">
          <span className="text-sm font-semibold text-text-1">
            {base}
            <span className="font-normal text-text-3"> / {quote}</span>
          </span>
          <span className="text-xs whitespace-nowrap text-text-3 tabular">
            {price === undefined
              ? listFailed
                ? '价格暂不可用'
                : listPending && pushed === undefined
                  ? '读取中…'
                  : '当前报价不可用'
              : `${formatNumber(price, digitsFor(price))} ${quote}`}
          </span>
          {price !== undefined && shown !== undefined && shown.availability !== 'AVAILABLE' && (
            <span className="text-xs text-warning-fg">参考价 · 当前有效性未确认</span>
          )}
        </span>
        <span className={`text-sm font-semibold tabular ${change === undefined ? 'text-text-3' : changeTone(change)}`}>
          {change === undefined ? '--' : `${formatSigned(change, 2)}%`}
        </span>
      </button>
    </li>
  )
}

export interface WatchListProps {
  symbols: readonly string[]
  tickers: readonly Ticker[] | undefined
  current: string
  /** The list could not be read this time; prices shown are from an earlier read or pushes. */
  listFailed: boolean
  onSelect: (symbol: string) => void
  /** Opens the watchlist editor; absent when the watchlist could not be read. */
  onEdit?: (() => void) | undefined
}

/**
 * The followed pairs, in the user's order. Choosing one makes it the page's pair. On a narrow screen the
 * list runs across the top of the page instead of down its side.
 */
export function WatchList({
  symbols,
  tickers,
  current,
  listFailed,
  onSelect,
  onEdit,
}: WatchListProps): React.JSX.Element {
  const bySymbol = new Map((tickers ?? []).map((ticker) => [ticker.symbol, ticker]))
  const followed = symbols.flatMap((symbol) => {
    const ticker = bySymbol.get(symbol)
    return ticker === undefined ? [] : [ticker]
  })
  const { up, down } = movesOf(followed)
  return (
    <nav
      aria-labelledby="market-watchlist"
      className="flex min-w-0 flex-col gap-2 rounded-panel bg-ink-1 p-3 shadow-panel"
    >
      <div className="flex items-baseline justify-between gap-2 px-2 pt-1">
        <h2 id="market-watchlist" className="text-md font-semibold text-text-1">
          自选 <span className="text-sm font-normal text-text-3 tabular">{symbols.length}</span>
        </h2>
        <p className="text-xs text-text-3 tabular">
          上涨 <span className="text-up-fg">{up}</span> · 下跌 <span className="text-down-fg">{down}</span>
        </p>
      </div>
      {onEdit !== undefined && (
        <Button variant="ghost" size="sm" className="self-start" onClick={onEdit}>
          管理自选
        </Button>
      )}
      <ul className="flex gap-1 overflow-x-auto max-lg:pb-1 lg:flex-col [&>li]:max-lg:min-w-52">
        {symbols.map((symbol) => (
          <Row
            key={symbol}
            symbol={symbol}
            ticker={bySymbol.get(symbol)}
            current={symbol === current}
            listFailed={listFailed}
            listPending={tickers === undefined && !listFailed}
            onSelect={onSelect}
          />
        ))}
      </ul>
      {listFailed && tickers !== undefined && (
        <p className="px-2 text-xs text-warning-fg">行情列表刷新失败，价格来自上次读取与实时推送。</p>
      )}
    </nav>
  )
}
