import { CaretDownIcon } from '@phosphor-icons/react/dist/csr/CaretDown'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { lazy, Suspense, useEffect, useId, useRef, useState } from 'react'

import { unreadAlertCountQuery } from '@/domains/alerts'
import { quoteReferenceLabel, useFusedQuote, type FusedQuote } from '@/domains/market'
import { useNow } from '@/shared/lib/clock'
import { formatAge, formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { useRealtimeHub, useRealtimeStatus, type RealtimeStatus } from '@/shared/lib/realtime'
import { ToleranceBand } from '@/shared/ui'

import { useSystemHealth, type SystemHealth } from './use-system-health'

// The panel's markup loads the first time someone opens it; the readings behind it are already here.
const StatusCenter = lazy(() => import('./StatusCenter').then((module) => ({ default: module.StatusCenter })))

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

function Segment({ children, className = '' }: { children: React.ReactNode; className?: string }): React.JSX.Element {
  return (
    <div
      className={`flex items-center gap-2.5 border-r border-rule px-2 whitespace-nowrap last:border-r-0 sm:px-4 ${className}`}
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
      <span className="inline-flex flex-col items-start justify-center">
        <span className="text-sm font-semibold text-text-1 tabular">{formatNumber(quote.price)}</span>
        {quoteReferenceLabel(quote) !== undefined && <span className="text-xs text-warning-fg">参考价</span>}
      </span>
      {/* How the sources stand joins the price where the bar has room for it. */}
      <span className="hidden w-[84px] min-[1700px]:block">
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
      <span className="hidden text-xs text-text-3 min-[1700px]:inline">{sourcesText}</span>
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
  const { quote, failed, unavailable } = useFusedQuote(platform, symbol, live)
  if (quote === undefined) {
    return (
      <>
        <span className="text-2xs tracking-wide text-text-3">{label}</span>
        <span className="text-xs text-text-3">{failed ? '价格不可用' : unavailable ? '暂无合格报价' : '读取中…'}</span>
      </>
    )
  }
  return <QuoteSummary label={label} quote={quote} />
}

const SUMMARY_TEXT: Readonly<Record<SystemHealth['summary']['tone'], string>> = {
  ok: 'text-consensus-fg',
  warning: 'text-warning-fg',
  critical: 'text-critical-fg',
  unknown: 'text-text-3',
}

/** The services in a few words: how many need a look, else how many cannot be told, else that all are fine. */
function summaryWords({ troubled, unknown }: SystemHealth['summary']): string {
  if (troubled > 0) return `${String(troubled)} 项异常`
  if (unknown > 0) return `${String(unknown)} 项未知`
  return '服务正常'
}

/**
 * The always-on reading at the top of every workspace (04 §7): whether the realtime link is up, the
 * fused BTC and ETH prices with how their sources stand, and how many alerts nobody has read.
 */
export function PulseStrip({ platform }: { platform: Platform }): React.JSX.Element {
  const realtime = useRealtimeStatus(useRealtimeHub())
  const { status, lastMessageAt } = realtime
  const now = useNow()
  const unread = useQuery(unreadAlertCountQuery(platform))
  const health = useSystemHealth(platform, realtime)
  const live = status === 'live'

  const [open, setOpen] = useState(false)
  // Once opened, the panel stays loaded.
  const [wanted, setWanted] = useState(false)
  if (open && !wanted) setWanted(true)
  const panelId = useId()
  // Why the unread count is unconfirmed, shown on a tap as well as read out.
  const [why, setWhy] = useState(false)
  const whyId = useId()
  const box = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!open) return undefined
    const closeOutside = (event: PointerEvent): void => {
      if (event.target instanceof Node && box.current?.contains(event.target) !== true) setOpen(false)
    }
    const closeOnEscape = (event: KeyboardEvent): void => {
      if (event.key !== 'Escape') return
      setOpen(false)
      button.current?.focus()
    }
    document.addEventListener('pointerdown', closeOutside)
    document.addEventListener('keydown', closeOnEscape)
    return () => {
      document.removeEventListener('pointerdown', closeOutside)
      document.removeEventListener('keydown', closeOnEscape)
    }
  }, [open])

  const words = summaryWords(health.summary)

  return (
    <div
      ref={box}
      className="relative"
      onBlur={(event) => {
        if (event.currentTarget.contains(event.relatedTarget)) return
        setOpen(false)
        setWhy(false)
      }}
    >
      <section aria-label="脉搏条" className="relative flex h-10 min-w-0 items-stretch overflow-x-auto">
        {/* What fits beside the sidebar and the tools: a phone keeps the summary and the unread count (the
            link's state is read out and counted in the summary); BTC joins from sm and ETH from xl, each as
            its price; how their sources stand joins from 1700px. */}
        <Segment>
          <span aria-hidden="true" className={`size-2 shrink-0 rounded-full max-sm:hidden ${LINK_DOT[status]}`} />
          <span className="text-2xs tracking-wide text-text-3 max-sm:sr-only">链路</span>
          <output className="text-sm font-medium text-text-1 max-sm:sr-only">{LINK_WORD[status]}</output>
          {lastMessageAt !== undefined && (
            <span className="text-xs text-text-3 tabular max-sm:hidden">{formatAge(lastMessageAt, now)}</span>
          )}
          <button
            ref={button}
            type="button"
            aria-expanded={open}
            aria-controls={panelId}
            aria-label={`系统状态：${words}`}
            onClick={() => {
              setOpen((value) => !value)
            }}
            className={`flex h-7 items-center gap-1 rounded-control px-2 text-xs font-semibold transition-colors duration-150 ease-out hover:bg-ink-2 ${SUMMARY_TEXT[health.summary.tone]}`}
          >
            {words}
            <CaretDownIcon
              size={10}
              aria-hidden="true"
              className={`transition-transform duration-150 ${open ? 'rotate-180' : ''}`}
            />
          </button>
        </Segment>
        {WATCHED.map(({ symbol, label }, index) => (
          <Segment key={symbol} className={index > 0 ? 'hidden xl:flex' : 'hidden sm:flex'}>
            <WatchedQuote platform={platform} symbol={symbol} label={label} live={live} />
          </Segment>
        ))}
        <Segment>
          {/* The count opens the alerts nobody has read, in every state. */}
          <Link
            to="/alerts"
            search={{ status: 'all', read: 'unread' }}
            className="-mx-2 flex h-7 items-center gap-2 rounded-control px-2 transition-colors duration-150 ease-out hover:bg-ink-2"
          >
            <span className="text-2xs tracking-wide text-text-3">
              未读<span className="max-sm:sr-only">预警</span>
            </span>
            {unread.data === undefined ? (
              <span className="text-xs text-text-3">{unread.isError ? '未知' : '读取中…'}</span>
            ) : (
              <span
                className={`text-sm font-bold tabular ${unread.data > 0 ? 'rounded-control bg-text-1 px-1.5 text-ink-1' : 'text-text-1'}`}
              >
                {String(unread.data)}
              </span>
            )}
          </Link>
          {unread.isError && (
            // The reason is read out with the word, and shown on a tap: not only in a hover title.
            <button
              type="button"
              aria-expanded={why}
              aria-controls={whyId}
              onClick={() => {
                setWhy((value) => !value)
              }}
              className="rounded-control px-1 text-xs text-warning-fg underline decoration-dotted underline-offset-2 transition-colors duration-150 ease-out hover:bg-ink-2"
            >
              未确认<span className="sr-only">：未读数获取失败，显示的是上次的结果</span>
            </button>
          )}
        </Segment>
      </section>
      <p
        id={whyId}
        hidden={!why || !unread.isError}
        className="absolute top-full right-0 z-30 mt-1 w-max max-w-[min(20rem,calc(100vw-2rem))] rounded-overlay bg-ink-1 px-3 py-2 text-xs text-text-2 shadow-overlay"
      >
        未读数获取失败，显示的是上次的结果。
      </p>
      <div
        id={panelId}
        hidden={!open}
        className="absolute top-full left-4 z-30 mt-1 max-h-[calc(100dvh-8rem)] w-[min(26rem,calc(100vw-2rem))] overflow-y-auto rounded-overlay bg-ink-1 shadow-overlay"
      >
        {wanted && (
          <Suspense fallback={<p className="px-4 py-3 text-sm text-text-3">正在打开…</p>}>
            <StatusCenter
              rows={health.rows}
              now={now}
              onNavigate={() => {
                setOpen(false)
              }}
            />
          </Suspense>
        )}
      </div>
    </div>
  )
}
