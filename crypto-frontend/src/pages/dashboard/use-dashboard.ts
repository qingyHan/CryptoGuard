import { useQuery } from '@tanstack/react-query'

import { alertQueries, unreadAlertCountQuery, type AlertBacklog, type AlertSummary } from '@/domains/alerts'
import {
  marketQueries,
  useFusedQuote,
  type Candle,
  type CandleInterval,
  type LiveQuote,
  type Ticker,
} from '@/domains/market'
import {
  monitorQueries,
  type PipelineLatency,
  type PipelineOverview,
  type QualityIncident,
  type QualitySnapshot,
  type Remediation,
  type SourcesHealth,
  type TrendPoint,
} from '@/domains/monitor'
import { isAccessDenied, useView, type View } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { useRealtimeHub, useRealtimeLive } from '@/shared/lib/realtime'

/** How many of the latest alerts the dashboard lists. */
const LATEST_ALERTS = 8
/** How many candles the price chart shows. */
const CANDLES = 120

/** A read that failed, named as the page names it, and whether the account may not read it at all. */
export interface SourceFailure {
  label: string
  denied: boolean
}

interface Read {
  isError: boolean
  error: unknown
  data: unknown
  refetch: () => Promise<unknown>
}

export interface Dashboard {
  btc: LiveQuote
  eth: LiveQuote
  candles: View<Candle[]>
  /** The 24-hour market of each tracked pair, for the coins' day change. */
  tickers: Ticker[] | undefined
  backlog: View<AlertBacklog>
  /** Unread alerts across the store: the same read as the pulse strip's. */
  unread: View<number>
  latest: View<AlertSummary[]>
  pipeline: View<PipelineOverview>
  latency: View<PipelineLatency>
  sources: View<SourcesHealth>
  quality: View<QualitySnapshot>
  incident: View<QualityIncident>
  remediation: View<Remediation>
  qualityTrend: View<TrendPoint[]>
  coverageTrend: View<TrendPoint[]>
  failures: SourceFailure[]
  allFailed: boolean
  /** Reads everything again: the page's retry after a total failure. */
  retry: () => void
}

const failureOf = (label: string, read: Read): SourceFailure[] =>
  read.isError ? [{ label, denied: isAccessDenied(read.error) }] : []

/**
 * Everything the dashboard reads, each source on its own. A source that fails keeps the data it had
 * and is listed in `failures`; the page as a whole fails only when every source has failed and none has
 * anything to show.
 */
export function useDashboard(platform: Platform, symbol: string, interval: CandleInterval): Dashboard {
  const live = useRealtimeLive(useRealtimeHub())
  const btc = useFusedQuote(platform, 'BTC-USDT', live)
  const eth = useFusedQuote(platform, 'ETH-USDT', live)
  const candles = useQuery(marketQueries.candles(platform, symbol, CANDLES, interval))
  const tickers = useQuery(marketQueries.tickers(platform, live))
  const backlog = useQuery(alertQueries.backlog(platform))
  const unread = useQuery(unreadAlertCountQuery(platform))
  const latest = useQuery(alertQueries.latest(platform, LATEST_ALERTS))
  const pipeline = useQuery(monitorQueries.pipeline(platform))
  const latency = useQuery(monitorQueries.latency(platform))
  const sources = useQuery(monitorQueries.sources(platform))
  const quality = useQuery(monitorQueries.quality(platform))
  const incident = useQuery(monitorQueries.incident(platform))
  const remediation = useQuery(monitorQueries.remediation(platform))
  const qualityTrend = useQuery(monitorQueries.qualityTrend(platform))
  const coverageTrend = useQuery(monitorQueries.coverageTrend(platform))

  const quotesFailed = btc.failed && eth.failed
  const reads: [string, Read][] = [
    ['价格走势', candles],
    ['预警统计', backlog],
    ['未读预警', unread],
    ['最新预警', latest],
    ['数据管道', pipeline],
    ['管道延迟', latency],
    ['行情源', sources],
    ['数据质量', quality],
    ['质量事件', incident],
    ['自动处置', remediation],
    ['质量趋势', qualityTrend],
    ['覆盖率趋势', coverageTrend],
  ]
  const failures: SourceFailure[] = [
    ...(quotesFailed ? [{ label: '融合行情', denied: false }] : []),
    ...reads.flatMap(([label, read]) => failureOf(label, read)),
  ]
  const nothingToShow =
    btc.quote === undefined && eth.quote === undefined && reads.every(([, read]) => read.data === undefined)
  const allFailed = failures.length === reads.length + 1 && nothingToShow

  return {
    btc,
    eth,
    candles: useView(candles),
    tickers: useView(tickers).data,
    backlog: useView(backlog),
    unread: useView(unread),
    latest: useView(latest),
    pipeline: useView(pipeline),
    latency: useView(latency),
    sources: useView(sources),
    quality: useView(quality),
    incident: useView(incident),
    remediation: useView(remediation),
    qualityTrend: useView(qualityTrend),
    coverageTrend: useView(coverageTrend),
    failures,
    allFailed,
    /** Reads everything again: the page's retry after a total failure. The quotes ask again on their own. */
    retry: (): void => {
      for (const [, read] of reads) void read.refetch()
    },
  }
}
