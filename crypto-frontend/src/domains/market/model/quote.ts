/**
 * A fused price and how each source stands behind it. Trust states come from the backend:
 * - adopted: the source is fused at full trust (`sourceTrust` = 1);
 * - down-weighted: it is fused with reduced trust (`sourceTrust` < 1: rolling quality or the
 *   cross-source deviation penalty, FusionPriceEngine);
 * - excluded: its combined trust fell to 0.2 or below, so the engine dropped it before fusing. It is
 *   listed in `sourceRollingTrust` but has no price in `sourcePrices`, so it has no offset either.
 */

import type { SnapshotDetail } from './snapshot-detail'

type TrustState = 'adopted' | 'down-weighted'

interface SourceReading {
  /** As the backend names it: `binance`, `okx`, … */
  name: string
  price: number
  /** Offset from the fused price in basis points (positive: above). */
  offsetBps: number
  /** The combined trust the source was fused with, 0–1; undefined when the backend did not say. */
  trust: number | undefined
  state: TrustState
  /** When the source's own quote was observed (epoch ms), when known. */
  observedAt: number | undefined
}

export interface QuoteValidity {
  availability?: 'AVAILABLE' | 'UNAVAILABLE' | 'UNKNOWN' | undefined
  /** Producer calculation time, used to order snapshots and withdrawals. */
  generatedAt?: number | undefined
  /** Absolute deadline derived from the source events; never extended by a read. */
  validUntil?: number | undefined
}

export interface QuoteUpdate extends QuoteValidity {
  symbol: string
  price: number | undefined
  /** When the fused snapshot was made (epoch ms), when known. */
  at: number | undefined
  /**
   * The change over the last five minutes, in percent: the backend compares the fused price with the
   * canonical open price five minutes earlier (MarketDataServiceImpl). Not a 24-hour change; that comes
   * with the market list.
   */
  change5m: number | undefined
  /** In name order. */
  sources: SourceReading[]
  /** Sources the engine excluded from this snapshot, by name. */
  excluded: string[]
  /** Weights, trust and origin from this same REST or pushed snapshot. */
  detail?: SnapshotDetail
}

/** A priced snapshot, which may be historical or expired. Availability is checked separately. */
export interface FusedQuote extends QuoteUpdate {
  price: number
}

/** The fields of a fused snapshot as both the REST endpoint and the price topic send them. */
export interface FusedSnapshot {
  symbol: string
  price: unknown
  timestamp?: unknown
  changePercent?: unknown
  sourcePrices?: unknown
  sourceTrust?: unknown
  sourceRollingTrust?: unknown
  sourceEventTimes?: unknown
  quoteOrigin?: unknown
  confidence?: unknown
  connectedSourceCount?: unknown
  selectedSourceCount?: unknown
  sourceWeights?: unknown
  /** The thresholds the collector fused with (FR-25): `exclusionTrust`, the deviation penalty's. */
  thresholds?: unknown
  availability?: unknown
  generatedAt?: unknown
  validUntil?: unknown
}

/**
 * A decimal as the backend sends it: a JSON number, a numeric string, or Jackson's typed BigDecimal
 * form `["java.math.BigDecimal", 67412.5]`. Anything else, and non-finite numbers, are undefined.
 */
export function decimalOf(value: unknown): number | undefined {
  if (Array.isArray(value)) return value.length === 2 ? decimalOf(value[1]) : undefined
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value === 'string' && /^-?\d+(\.\d+)?([eE][-+]?\d+)?$/.test(value.trim())) {
    const parsed = Number(value)
    return Number.isFinite(parsed) ? parsed : undefined
  }
  return undefined
}

function entriesOf(value: unknown): [string, unknown][] {
  return typeof value === 'object' && value !== null && !Array.isArray(value) ? Object.entries(value) : []
}

export function quoteInstantOf(value: unknown): number | undefined {
  if (typeof value === 'string') {
    const parsed = Date.parse(value)
    return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : undefined
  }
  const decimal = decimalOf(value)
  return decimal !== undefined && Number.isSafeInteger(decimal) && decimal > 0 ? decimal : undefined
}

export function quoteValidityOf(
  snapshot: Pick<FusedSnapshot, 'availability' | 'generatedAt' | 'validUntil'>,
): QuoteValidity {
  return {
    availability:
      snapshot.availability === 'AVAILABLE' || snapshot.availability === 'UNAVAILABLE'
        ? snapshot.availability
        : 'UNKNOWN',
    generatedAt:
      typeof snapshot.generatedAt === 'number' && Number.isSafeInteger(snapshot.generatedAt) && snapshot.generatedAt > 0
        ? snapshot.generatedAt
        : undefined,
    validUntil: quoteInstantOf(snapshot.validUntil),
  }
}

export function isQuoteCurrent(quote: QuoteValidity & { at?: number | undefined }, now: number): boolean {
  return (
    quote.availability === 'AVAILABLE' &&
    quote.at !== undefined &&
    quote.generatedAt !== undefined &&
    quote.validUntil !== undefined &&
    quote.validUntil > quote.at &&
    quote.validUntil > quote.generatedAt &&
    quote.validUntil > now
  )
}

/** The reference label is explicit even for legacy snapshots without validity metadata. */
export function quoteReferenceLabel(quote: FusedQuote): string | undefined {
  // Consumers receive the deadline-projected state from useQuoteExpiry, not the raw wire value.
  if (quote.availability === 'AVAILABLE') return undefined
  return quote.detail?.origin === 'historical' ? '历史参考价 · 当前报价不可用' : '上次快照 · 当前有效性未确认'
}

/** A withdrawal is a valid state transition, even though it deliberately carries no price. */
export function quoteUpdateFrom(snapshot: FusedSnapshot): QuoteUpdate | undefined {
  const priced = fusedQuoteFrom(snapshot)
  if (priced !== undefined) return priced
  const validity = quoteValidityOf(snapshot)
  if (validity.availability !== 'UNAVAILABLE' || validity.generatedAt === undefined) return undefined
  return {
    ...validity,
    symbol: snapshot.symbol,
    price: undefined,
    at: undefined,
    change5m: undefined,
    sources: [],
    excluded: [],
  }
}

export function isPricedQuote(quote: QuoteUpdate | undefined): quote is FusedQuote {
  return quote?.price !== undefined
}

/** The quote a snapshot describes; undefined when it has no usable fused price. */
export function fusedQuoteFrom(snapshot: FusedSnapshot): FusedQuote | undefined {
  const price = decimalOf(snapshot.price)
  if (price === undefined || price <= 0) return undefined
  const trusts = new Map(entriesOf(snapshot.sourceTrust).map(([name, value]) => [name, decimalOf(value)]))
  const observed = new Map(entriesOf(snapshot.sourceEventTimes).map(([name, value]) => [name, quoteInstantOf(value)]))
  const sources: SourceReading[] = []
  for (const [name, value] of entriesOf(snapshot.sourcePrices)) {
    const sourcePrice = decimalOf(value)
    if (sourcePrice === undefined || sourcePrice <= 0) continue
    const trust = trusts.get(name)
    sources.push({
      name,
      price: sourcePrice,
      offsetBps: (sourcePrice / price - 1) * 10_000,
      trust,
      state: trust !== undefined && trust < 1 ? 'down-weighted' : 'adopted',
      observedAt: observed.get(name),
    })
  }
  const priced = new Set(sources.map((source) => source.name))
  return {
    ...quoteValidityOf(snapshot),
    symbol: snapshot.symbol,
    price,
    at: quoteInstantOf(snapshot.timestamp),
    change5m: decimalOf(snapshot.changePercent),
    sources: sources.toSorted((a, b) => a.name.localeCompare(b.name)),
    excluded: entriesOf(snapshot.sourceRollingTrust)
      .map(([name]) => name)
      .filter((name) => !priced.has(name))
      .toSorted(),
  }
}

/**
 * Whether `next` should replace `current`: a snapshot never replaces a later one, and one without a
 * time never replaces one with a time (a slow REST answer must not undo a newer push).
 */
export function isNewer(next: QuoteUpdate, current: QuoteUpdate | undefined): boolean {
  if (current === undefined) return true
  if (current.generatedAt !== undefined || next.generatedAt !== undefined) {
    return (
      next.generatedAt !== undefined && (current.generatedAt === undefined || next.generatedAt >= current.generatedAt)
    )
  }
  if (current.at === undefined) return true
  return next.at !== undefined && next.at >= current.at
}
