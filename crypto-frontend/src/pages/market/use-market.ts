import { useQuery } from '@tanstack/react-query'

import {
  marketQueries,
  useFusedQuote,
  type FundingHistory,
  type LiveQuote,
  type Ticker,
  type Watchlist,
} from '@/domains/market'
import { monitorQueries, type SourcesHealth } from '@/domains/monitor'
import { useView, type View } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { useRealtimeHub, useRealtimeLive } from '@/shared/lib/realtime'

export interface MarketLists {
  /** Whether pushes are arriving; the page polls faster without them. */
  live: boolean
  watchlist: View<Watchlist>
  tickers: View<Ticker[]>
}

/** The pairs the user follows and every tracked pair's market. */
export function useMarketLists(platform: Platform): MarketLists {
  const live = useRealtimeLive(useRealtimeHub())
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const tickers = useQuery(marketQueries.tickers(platform, live))
  return { live, watchlist: useView(watchlist), tickers: useView(tickers) }
}

export interface PairReads {
  /** The pair's fused quote, pushes included, with the REST snapshot's detail. */
  quote: LiveQuote
  /** The exchanges' connections, read for the whole shell (status center, dashboard). */
  sources: View<SourcesHealth>
  funding: View<FundingHistory>
  /** Reads the funding facts again. */
  retryFunding: () => void
}

/** What the page reads about the pair `symbol` besides its chart, each read on its own. */
export function usePairReads(platform: Platform, symbol: string, live: boolean): PairReads {
  const quote = useFusedQuote(platform, symbol, live)
  const sources = useQuery(monitorQueries.sources(platform))
  const funding = useQuery(marketQueries.funding(platform, symbol))
  return {
    quote,
    sources: useView(sources),
    funding: useView(funding),
    retryFunding: () => {
      void funding.refetch()
    },
  }
}
