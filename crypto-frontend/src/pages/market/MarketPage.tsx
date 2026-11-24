import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useState } from 'react'

import { CopilotLaunchButton } from '@/domains/cognition'
import { comparisonOf, normalizeSymbol, type CandleInterval } from '@/domains/market'
import type { Platform } from '@/shared/lib/platform'
import { Notice, PageHeader } from '@/shared/ui'

import { FundingSection } from './FundingSection'
import { PriceChart, type MomentPointer } from './PriceChart'
import { QuoteHeader } from './QuoteHeader'
import { SourceComparison } from './SourceComparison'
import { momentOf } from './use-chart'
import { useMarketLists, usePairReads } from './use-market'
import { WatchList } from './WatchList'
import { WatchlistDialog } from './WatchlistDialog'

/** The pair a page without one opens on, when the user follows nothing the backend tracks. */
const FALLBACK_SYMBOL = 'BTC-USDT'

export interface MarketPageProps {
  platform: Platform
  /** The pair asked for in the address, as written there; the first followed pair when absent or unreadable. */
  symbol: string | undefined
  interval: CandleInterval
  /** A moment to open the chart at, as written in the address. */
  at: number | string | undefined
  /** What pointed to the moment (an alert, one of its evidence nodes), as written in the address. */
  pointer?: MomentPointer
  onSymbol: (symbol: string) => void
  onInterval: (interval: CandleInterval) => void
  /** Leaves the moment for the live chart. */
  onLatest: () => void
}

/**
 * The market workbench, built around one pair: is its price trustworthy right now, and where do the
 * sources disagree. Choosing a pair in the list changes everything on the page; there is no second
 * pair selector. Each part is read on its own and keeps what it had when a refresh fails.
 */
export function MarketPage({
  platform,
  symbol,
  interval,
  at,
  pointer,
  onSymbol,
  onInterval,
  onLatest,
}: MarketPageProps): React.JSX.Element {
  const lists = useMarketLists(platform)
  const [editing, setEditing] = useState(false)
  // Each opening of the editor starts from what is saved.
  const [opening, setOpening] = useState(0)
  const tracked = lists.tickers.data?.map((ticker) => ticker.symbol) ?? []
  // Without a watchlist, every tracked pair is listed, so the page still has something to choose from.
  const symbols = lists.watchlist.data?.selected ?? tracked
  const asked = symbol === undefined ? undefined : normalizeSymbol(symbol)
  const current = asked ?? symbols[0] ?? FALLBACK_SYMBOL
  const reads = usePairReads(platform, current, lists.live)
  const quote = reads.quote.quote?.symbol === current ? reads.quote.quote : undefined
  const ticker = lists.tickers.data?.find((each) => each.symbol === current)
  const comparison = quote === undefined ? undefined : comparisonOf(quote, quote.detail)

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="行情中心"
        actions={
          <CopilotLaunchButton
            input={{
              kind: 'MARKET',
              symbol: current,
              at: momentOf(at),
              sourceRoute: '/market',
              label: `来自行情中心 · ${current}`,
              initialMessage: '请结合当前 K 线、预警、套利、资金费率和模型特征，对该交易对进行只读研判。',
            }}
          />
        }
      />
      {lists.watchlist.failed && lists.watchlist.data === undefined && (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="自选暂不可用">
          {lists.watchlist.denied ? '当前账号不能读取自选。' : '自选读取失败。'}
          {tracked.length > 0 ? '下面列出后端正在采集的全部交易对。' : ''}
        </Notice>
      )}
      {lists.watchlist.data !== undefined && (
        <WatchlistDialog
          key={opening}
          platform={platform}
          open={editing}
          watchlist={lists.watchlist.data}
          onClose={() => {
            setEditing(false)
          }}
          onSaved={(saved) => {
            // A pair no longer followed stops being the page's pair.
            const [first] = saved
            if (!saved.includes(current) && first !== undefined) onSymbol(first)
          }}
        />
      )}
      <div className="grid items-start gap-6 lg:grid-cols-[18rem_minmax(0,1fr)]">
        <WatchList
          symbols={symbols}
          tickers={lists.tickers.data}
          current={current}
          listFailed={lists.tickers.failed}
          onSelect={onSymbol}
          onEdit={
            lists.watchlist.data === undefined
              ? undefined
              : () => {
                  setOpening((count) => count + 1)
                  setEditing(true)
                }
          }
        />
        <div className="flex min-w-0 flex-col gap-6">
          <QuoteHeader
            symbol={current}
            quote={quote}
            quoteFailed={reads.quote.failed}
            quoteUnavailable={reads.quote.unavailable}
            ticker={ticker}
            comparison={comparison}
          />
          <PriceChart
            platform={platform}
            symbol={current}
            interval={interval}
            at={momentOf(at)}
            pointer={pointer}
            onInterval={onInterval}
            onLatest={onLatest}
            quote={quote}
          />
          <SourceComparison
            symbol={current}
            comparison={comparison}
            snapshotFailed={reads.quote.failed || reads.quote.stale}
            sources={reads.sources}
          />
          <FundingSection symbol={current} funding={reads.funding} onRetry={reads.retryFunding} />
        </div>
      </div>
    </div>
  )
}
