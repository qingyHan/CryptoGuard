import { useQuery } from '@tanstack/react-query'
import { useCallback, useSyncExternalStore } from 'react'

import type { Platform } from '@/shared/lib/platform'
import { topics, useRealtimeHub, type RealtimeHub } from '@/shared/lib/realtime'

import { marketQueries } from '../api/queries'
import { detailOf } from '../model/comparison'
import {
  isPricedQuote,
  quoteUpdateFrom,
  isNewer,
  type FusedQuote,
  type FusedSnapshot,
  type QuoteUpdate,
} from '../model/quote'
import { useQuoteExpiry } from './use-quote-expiry'

/**
 * The quote a push on `/topic/price/{symbol}` carries (WebSocketPushService.pushPriceUpdate): the
 * collector's fused snapshot, naming the price `fusedPrice` (sometimes also `price`) and the symbol
 * `stdSymbol` (sometimes `symbol`). Anything else is not a price push.
 */
function quoteFromPush(message: unknown): QuoteUpdate | undefined {
  if (typeof message !== 'object' || message === null) return undefined
  const field = (name: string): unknown =>
    name in message ? Object.getOwnPropertyDescriptor(message, name)?.value : undefined
  const symbol = field('stdSymbol') ?? field('symbol')
  if (typeof symbol !== 'string') return undefined
  const snapshot: FusedSnapshot = {
    symbol,
    price: field('fusedPrice') ?? field('price'),
    quoteOrigin: 'FUSED_SNAPSHOT',
    timestamp: field('timestamp'),
    changePercent: field('changePercent'),
    sourcePrices: field('sourcePrices'),
    sourceTrust: field('sourceTrust'),
    sourceRollingTrust: field('sourceRollingTrust'),
    sourceEventTimes: field('sourceEventTimes'),
    sourceWeights: field('sourceWeights'),
    confidence: field('confidence'),
    connectedSourceCount: field('connectedSourceCount'),
    selectedSourceCount: field('selectedSourceCount'),
    thresholds: field('thresholds'),
    availability: field('availability'),
    validUntil: field('validUntil'),
    generatedAt: field('generatedAt'),
  }
  const quote = quoteUpdateFrom(snapshot)
  return quote === undefined ? undefined : { ...quote, detail: detailOf(snapshot) }
}

/**
 * The newest pushed quote of each symbol, kept outside React and outside the query cache (02 §3.3):
 * pushes arrive up to ten times a second per symbol, so readers hear of them at most once per animation
 * frame, and each only of its own symbol. The query cache keeps the REST snapshots.
 */
interface QuoteStore {
  get: (symbol: string) => QuoteUpdate | undefined
  subscribe: (symbol: string, listener: () => void) => () => void
}

function createQuoteStore(hub: RealtimeHub): QuoteStore {
  const current = new Map<string, QuoteUpdate>()
  const pending = new Map<string, QuoteUpdate>()
  const readers = new Map<string, { listeners: Set<() => void>; release: () => void }>()
  let frame: number | undefined

  const flush = (): void => {
    frame = undefined
    const arrived = [...pending.values()]
    pending.clear()
    for (const quote of arrived) {
      current.set(quote.symbol, quote)
      for (const listener of readers.get(quote.symbol)?.listeners ?? []) listener()
    }
  }

  const offer = (quote: QuoteUpdate): void => {
    if (!isNewer(quote, pending.get(quote.symbol) ?? current.get(quote.symbol))) return
    pending.set(quote.symbol, quote)
    frame ??= requestAnimationFrame(flush)
  }

  return {
    get: (symbol) => current.get(symbol),
    subscribe(symbol, listener) {
      let entry = readers.get(symbol)
      if (entry === undefined) {
        // Every component reads the same store; only the store decodes the topic's incoming snapshot.
        const release = hub.subscribe(topics.price(symbol), (message) => {
          const quote = quoteFromPush(message)
          if (quote?.symbol === symbol) offer(quote)
        })
        entry = { listeners: new Set(), release }
        readers.set(symbol, entry)
      }
      const { listeners, release } = entry
      listeners.add(listener)
      return () => {
        if (listeners.delete(listener) && listeners.size === 0) {
          readers.delete(symbol)
          release()
          if (readers.size === 0 && frame !== undefined) {
            cancelAnimationFrame(frame)
            flush()
          }
        }
      }
    },
  }
}

/** One store per realtime link, so a new sign-in starts from nothing. */
const stores = new WeakMap<RealtimeHub, QuoteStore>()

function storeOf(hub: RealtimeHub): QuoteStore {
  const existing = stores.get(hub)
  if (existing !== undefined) return existing
  const created = createQuoteStore(hub)
  stores.set(hub, created)
  return created
}

export interface LiveQuote {
  /** The REST snapshot, or a newer pushed quote when one has arrived. */
  quote: FusedQuote | undefined
  /** A REST read failed and no priced snapshot can be shown. */
  failed: boolean
  /** The producer explicitly withdrew its quote; this is not a failed HTTP read. */
  unavailable: boolean
  /** The latest REST read failed while a previously received or pushed quote is still shown. */
  stale: boolean
}

/**
 * The newest quote pushed on `/topic/price/{symbol}` while mounted, without reading the REST snapshot:
 * for lists that already have a price per pair and only want it kept current.
 */
export function usePushedQuote(symbol: string): QuoteUpdate | undefined {
  const hub = useRealtimeHub()
  const store = storeOf(hub)
  const subscribe = useCallback((listener: () => void) => store.subscribe(symbol, listener), [store, symbol])
  const getSnapshot = useCallback(() => store.get(symbol), [store, symbol])
  return useSyncExternalStore(subscribe, getSnapshot)
}

/**
 * The fused price of `symbol`: the REST snapshot (polled while the link is down, `live` false), replaced
 * by any newer push on `/topic/price/{symbol}` while mounted. A push older than what is shown is ignored.
 */
export function useFusedQuote(platform: Platform, symbol: string, live: boolean): LiveQuote {
  const pushed = usePushedQuote(symbol)
  const snapshot = useQuery(marketQueries.fusedPrice(platform, symbol, live))
  const newest = useQuoteExpiry(pushed !== undefined && isNewer(pushed, snapshot.data) ? pushed : snapshot.data)
  // Price, source weights and qualification must describe the same calculation. A newer push does
  // not inherit a historical origin, confidence or five-minute change from an earlier REST answer.
  // A canonical historical fallback stays a labelled reference even after a newer withdrawal.
  // A live snapshot from before the withdrawal must never be revived through this path.
  const reference =
    isPricedQuote(snapshot.data) && snapshot.data.detail?.origin === 'historical' ? snapshot.data : undefined
  const quote = isPricedQuote(newest) ? newest : reference
  return {
    quote,
    failed: quote === undefined && snapshot.isError,
    unavailable: quote === undefined && newest?.availability === 'UNAVAILABLE',
    stale: quote !== undefined && snapshot.isError,
  }
}
