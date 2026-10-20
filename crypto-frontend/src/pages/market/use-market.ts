import { useQuery } from '@tanstack/react-query'

import {
  marketQueries,
  useFusedQuote,
  type Candle,
  type CandleInterval,
  type LiveQuote,
  type Ticker,
  type Watchlist,
} from '@/domains/market'
import { monitorQueries, type SourcesHealth } from '@/domains/monitor'
import { isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { useRealtimeHub, useRealtimeStatus } from '@/shared/lib/realtime'

/** How many candles the chart reads: enough to scroll back a while at any interval. */
const CANDLES = 200

/** A read as the page shows it: data the account may not read is dropped, not kept on screen. */
export interface View<T> {
  data: T | undefined
  /** The latest read failed; `data`, when present, is from an earlier one. */
  failed: boolean
  denied: boolean
}

function viewOf<T>(read: { data: T | undefined; isError: boolean; error: unknown }): View<T> {
  const denied = read.isError && isAccessDenied(read.error)
  return { data: denied ? undefined : read.data, failed: read.isError, denied }
}

export interface MarketLists {
  /** Whether pushes are arriving; the page polls faster without them. */
  live: boolean
  watchlist: View<Watchlist>
  tickers: View<Ticker[]>
}

/** The pairs the user follows and every tracked pair's market. */
export function useMarketLists(platform: Platform): MarketLists {
  const live = useRealtimeStatus(useRealtimeHub()).status === 'live'
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const tickers = useQuery(marketQueries.tickers(platform, live))
  return { live, watchlist: viewOf(watchlist), tickers: viewOf(tickers) }
}

export interface PairReads {
  /** The pair's fused quote, pushes included, with the REST snapshot's detail. */
  quote: LiveQuote
  /** The exchanges' connections, read for the whole shell (status center, dashboard). */
  sources: View<SourcesHealth>
  candles: View<Candle[]>
}

/** What the page reads about the pair `symbol` at `interval`, each read on its own. */
export function usePairReads(platform: Platform, symbol: string, interval: CandleInterval, live: boolean): PairReads {
  const quote = useFusedQuote(platform, symbol, live)
  const sources = useQuery(monitorQueries.sources(platform))
  const candles = useQuery(marketQueries.candles(platform, symbol, CANDLES, interval))
  return { quote, sources: viewOf(sources), candles: viewOf(candles) }
}
