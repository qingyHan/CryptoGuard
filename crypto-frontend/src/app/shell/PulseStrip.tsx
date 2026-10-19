import { useQuery } from '@tanstack/react-query'
import { useEffect, useState } from 'react'

import { alertQueries } from '@/domains/alerts'
import { useFusedQuote, type FusedQuote } from '@/domains/market'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { useRealtimeHub, useRealtimeStatus, type RealtimeStatus } from '@/shared/lib/realtime'
import { ToleranceBand } from '@/shared/ui'

/** The symbols the strip watches (07 §0): the two that move the whole market. */
const WATCHED = [
  { symbol: 'BTC-USDT', label: 'BTC' },
  { symbol: 'ETH-USDT', label: 'ETH' },
] as const

const LINK_WORD: Readonly<Record<RealtimeStatus, string>> = {
  idle: '未连接',
  connecting: '连接中',
  live: '实时',
  reconnecting: '重连中 · 轮询',
  offline: '离线 · 轮询',
  unauthorized: '需要重新登录',
}

const LINK_DOT: Readonly<Record<RealtimeStatus, string>> = {
  idle: 'bg-text-3',
  connecting: 'bg-info-fg',
  live: 'bg-consensus-fg motion-safe:animate-pulse',
  reconnecting: 'bg-warning-fg',
  offline: 'bg-critical-fg',
  unauthorized: 'bg-critical-fg',
}

/** The current time, moving on every second, for "3 秒前" readings. */
function useNow(): number {
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const timer = setInterval(() => {
      setNow(Date.now())
    }, 1_000)
    return () => {
      clearInterval(timer)
    }
  }, [])
  return now
}

/** "刚刚", "12 秒前", "3 分钟前", "2 小时前". */
function ageOf(at: number, now: number): string {
  const seconds = Math.max(0, Math.round((now - at) / 1_000))
  if (seconds < 2) return '刚刚'
  if (seconds < 60) return `${String(seconds)} 秒前`
  if (seconds < 3_600) return `${String(Math.floor(seconds / 60))} 分钟前`
  return `${String(Math.floor(seconds / 3_600))} 小时前`
}

function Segment({ children, className = '' }: { children: React.ReactNode; className?: string }): React.JSX.Element {
  return (
    <div
      className={`flex items-center gap-2.5 border-r border-rule px-4 whitespace-nowrap last:border-r-0 ${className}`}
    >
      {children}
    </div>
  )
}

function QuoteSummary({ label, quote }: { label: string; quote: FusedQuote }): React.JSX.Element {
  const adopted = quote.sources.filter((source) => source.state === 'adopted').length
  const sourcesText = `${String(quote.sources.length)} 源${quote.excluded.length > 0 ? ` · 剔除 ${String(quote.excluded.length)}` : ''}`
  return (
    <>
      <span className="text-2xs tracking-wide text-text-3">{label}</span>
      <span className="text-sm font-semibold text-text-1 tabular">{formatNumber(quote.price)}</span>
      <span className="w-[84px]">
        <ToleranceBand
          compact
          width={168}
          label={`${label} 各源相对融合价的偏离：${String(adopted)} 个采纳，${String(quote.sources.length - adopted)} 个降权，${String(quote.excluded.length)} 个剔除`}
          readings={quote.sources.map((source) => ({
            name: source.name,
            offset: source.offsetBps,
            state: source.state === 'adopted' ? 'consensus' : 'drift',
          }))}
        />
      </span>
      <span className="text-xs text-text-3">{sourcesText}</span>
    </>
  )
}

function WatchedQuote({
  platform,
  symbol,
  label,
  live,
}: {
  platform: Platform
  symbol: string
  label: string
  live: boolean
}): React.JSX.Element {
  const { quote, failed } = useFusedQuote(platform, symbol, live)
  if (quote === undefined) {
    return (
      <>
        <span className="text-2xs tracking-wide text-text-3">{label}</span>
        <span className="text-xs text-text-3">{failed ? '价格不可用' : '读取中…'}</span>
      </>
    )
  }
  return <QuoteSummary label={label} quote={quote} />
}

/**
 * The always-on reading at the top of every workspace (04 §7): whether the realtime link is up, the
 * fused BTC and ETH prices with how their sources stand, and how many alerts nobody has read.
 */
export function PulseStrip({ platform }: { platform: Platform }): React.JSX.Element {
  const { status, lastMessageAt } = useRealtimeStatus(useRealtimeHub())
  const now = useNow()
  const unread = useQuery(alertQueries.unreadCount(platform))
  const live = status === 'live'

  return (
    <section aria-label="脉搏条" className="flex h-10 min-w-0 items-stretch overflow-x-auto">
      <Segment>
        <span aria-hidden="true" className={`size-2 shrink-0 rounded-full ${LINK_DOT[status]}`} />
        <span className="text-2xs tracking-wide text-text-3">链路</span>
        <output className="text-sm font-medium text-text-1">{LINK_WORD[status]}</output>
        {lastMessageAt !== undefined && (
          <span className="text-xs text-text-3 tabular">{ageOf(lastMessageAt, now)}</span>
        )}
      </Segment>
      {/* On a narrow screen the unread count comes before the price, which may then be cut short. */}
      {WATCHED.map(({ symbol, label }, index) => (
        <Segment key={symbol} className={index > 0 ? 'hidden md:flex' : 'max-md:order-2 max-md:border-r-0'}>
          <WatchedQuote platform={platform} symbol={symbol} label={label} live={live} />
        </Segment>
      ))}
      <Segment className="max-md:order-1 max-md:border-r">
        <span className="text-2xs tracking-wide text-text-3">未读预警</span>
        {unread.data === undefined ? (
          <span className="text-xs text-text-3">{unread.isError ? '未知' : '读取中…'}</span>
        ) : (
          <span
            className={`text-sm font-bold tabular ${unread.data > 0 ? 'rounded-control bg-critical px-1.5 text-on-critical' : 'text-text-1'}`}
          >
            {String(unread.data)}
          </span>
        )}
        {unread.isError && (
          <span className="text-xs text-warning-fg" title="未读数获取失败，显示的是上次的结果">
            未确认
          </span>
        )}
      </Segment>
    </section>
  )
}
