import { useQuery } from '@tanstack/react-query'

import { marketQueries, type FundingHistory, type Ticker, type Watchlist } from '@/domains/market'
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

interface MarketFunding {
  funding: View<FundingHistory>
  /** Reads the funding facts again. */
  retryFunding: () => void
}

export function useMarketFunding(platform: Platform, symbol: string): MarketFunding {
  const funding = useQuery(marketQueries.funding(platform, symbol))
  return {
    funding: useView(funding),
    retryFunding: () => {
      void funding.refetch()
    },
  }
}
