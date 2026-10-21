import { useQuery } from '@tanstack/react-query'
import { useSyncExternalStore } from 'react'

import type { Platform } from '@/shared/lib/platform'
import { topics, useRealtimeHub, useRealtimeTopic, type RealtimeHub } from '@/shared/lib/realtime'

import { marketQueries } from '../api/queries'
import { fusedQuoteFrom, isNewer, type FusedQuote } from '../model/quote'

/**
 * The quote a push on `/topic/price/{symbol}` carries (WebSocketPushService.pushPriceUpdate): the
 * collector's fused snapshot, naming the price `fusedPrice` (sometimes also `price`) and the symbol
 * `stdSymbol` (sometimes `symbol`). Anything else is not a price push.
 */
function quoteFromPush(message: unknown): FusedQuote | undefined {
  if (typeof message !== 'object' || message === null) return undefined
  const field = (name: string): unknown =>
    name in message ? Object.getOwnPropertyDescriptor(message, name)?.value : undefined
  const symbol = field('stdSymbol') ?? field('symbol')
  if (typeof symbol !== 'string') return undefined
  return fusedQuoteFrom({
    symbol,
    price: field('fusedPrice') ?? field('price'),
    timestamp: field('timestamp'),
    changePercent: field('changePercent'),
    sourcePrices: field('sourcePrices'),
    sourceTrust: field('sourceTrust'),
    sourceRollingTrust: field('sourceRollingTrust'),
    sourceEventTimes: field('sourceEventTimes'),
  })
}

/**
 * The newest pushed quote of each symbol, kept outside React and outside the query cache (02 §3.3):
 * pushes arrive up to ten times a second per symbol, so readers hear of them at most once per animation
 * frame, and each only of its own symbol. The query cache keeps the REST snapshots.
 */
interface QuoteStore {
  get: (symbol: string) => FusedQuote | undefined
  /** Takes a pushed quote unless an equally new one is already held; readers hear of it on the next frame. */
  offer: (quote: FusedQuote) => void
  subscribe: (symbol: string, listener: () => void) => () => void
}

function createQuoteStore(): QuoteStore {
  const current = new Map<string, FusedQuote>()
  const pending = new Map<string, FusedQuote>()
  const listeners = new Map<string, Set<() => void>>()
  let frame: number | undefined

  const flush = (): void => {
    frame = undefined
    const arrived = [...pending.values()]
    pending.clear()
    for (const quote of arrived) {
      current.set(quote.symbol, quote)
      for (const listener of listeners.get(quote.symbol) ?? []) listener()
    }
  }

  return {
    get: (symbol) => current.get(symbol),
    offer(quote) {
      if (!isNewer(quote, pending.get(quote.symbol) ?? current.get(quote.symbol))) return
      pending.set(quote.symbol, quote)
      frame ??= requestAnimationFrame(flush)
    },
    subscribe(symbol, listener) {
      const forSymbol = listeners.get(symbol) ?? new Set<() => void>()
      listeners.set(symbol, forSymbol)
      forSymbol.add(listener)
      return () => {
        forSymbol.delete(listener)
        if (forSymbol.size === 0) listeners.delete(symbol)
      }
    },
  }
}

/** One store per realtime link, so a new sign-in starts from nothing. */
const stores = new WeakMap<RealtimeHub, QuoteStore>()

function storeOf(hub: RealtimeHub): QuoteStore {
  const existing = stores.get(hub)
  if (existing !== undefined) return existing
  const created = createQuoteStore()
  stores.set(hub, created)
  return created
}

export interface LiveQuote {
  /** The REST snapshot, or a newer pushed quote when one has arrived. */
  quote: FusedQuote | undefined
  /** No quote could be read at all. */
  failed: boolean
  /** The latest REST read failed while a quote is shown: its snapshot detail is from before. */
  stale: boolean
}

/**
 * The newest quote pushed on `/topic/price/{symbol}` while mounted, without reading the REST snapshot:
 * for lists that already have a price per pair and only want it kept current.
 */
export function usePushedQuote(symbol: string): FusedQuote | undefined {
  const hub = useRealtimeHub()
  const store = storeOf(hub)
  useRealtimeTopic(hub, topics.price(symbol), (message) => {
    const quote = quoteFromPush(message)
    if (quote?.symbol === symbol) store.offer(quote)
  })
  return useSyncExternalStore(
    (listener) => store.subscribe(symbol, listener),
    () => store.get(symbol),
  )
}

/**
 * The fused price of `symbol`: the REST snapshot (polled while the link is down, `live` false), replaced
 * by any newer push on `/topic/price/{symbol}` while mounted. A push older than what is shown is ignored.
 */
export function useFusedQuote(platform: Platform, symbol: string, live: boolean): LiveQuote {
  const pushed = usePushedQuote(symbol)
  const snapshot = useQuery(marketQueries.fusedPrice(platform, symbol, live))
  const newest = pushed !== undefined && isNewer(pushed, snapshot.data) ? pushed : snapshot.data
  // Pushes often leave out the short-term change and never carry the snapshot's detail; the snapshot's
  // figures stand until a push brings its own.
  const detail = snapshot.data?.detail
  const quote =
    newest === undefined || newest === snapshot.data
      ? newest
      : {
          ...newest,
          change5m: newest.change5m ?? snapshot.data?.change5m,
          ...(detail === undefined ? {} : { detail }),
        }
  return {
    quote,
    failed: quote === undefined && snapshot.isError,
    stale: quote !== undefined && snapshot.isError,
  }
}
