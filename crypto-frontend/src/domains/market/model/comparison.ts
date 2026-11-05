/**
 * How each source stands behind one fused price. Three different things are kept apart: whether a
 * source is connected (its heartbeat, read elsewhere), whether it has a quote in this snapshot, and
 * whether the fusion took it in and with what weight. The fused price is the weighted median of the
 * sources' quotes (FusionPriceEngine), so it is always one source's real quote; a source's weight is
 * its base weight × data quality × rolling trust × deviation penalty, not a share.
 */
import { decimalOf, type FusedQuote, type FusedSnapshot } from './quote'
import type { QuoteOrigin, RollingTrust, RollingTrustStatus, SnapshotDetail } from './snapshot-detail'

const ORIGIN: Readonly<Record<string, QuoteOrigin>> = {
  FUSED_SNAPSHOT: 'fused',
  SOURCE_SNAPSHOT: 'single-source',
  HISTORICAL_KLINE: 'historical',
}

const NOT_CURRENT: Readonly<Record<string, RollingTrustStatus>> = {
  MISSING: 'missing',
  INVALID: 'invalid',
  FUTURE: 'future',
  STALE: 'stale',
  ERROR: 'error',
}

function fieldOf(value: object, name: string): unknown {
  return name in value ? Object.getOwnPropertyDescriptor(value, name)?.value : undefined
}

function entriesOf(value: unknown): [string, unknown][] {
  return typeof value === 'object' && value !== null && !Array.isArray(value) ? Object.entries(value) : []
}

/** A JSON number only: booleans and numeric strings are not scores. */
const numberOf = (value: unknown): number | undefined =>
  typeof value === 'number' && Number.isFinite(value) ? value : undefined
const positiveInteger = (value: unknown): number | undefined => {
  const number = numberOf(value)
  return number !== undefined && Number.isSafeInteger(number) && number > 0 ? number : undefined
}

const UNKNOWN: RollingTrust = { status: 'unknown', score: undefined, factor: undefined, evaluatedAt: undefined }

/** One source's rolling trust, believed only when it is consistent with itself. */
export function rollingTrustOf(value: unknown): RollingTrust {
  if (typeof value !== 'object' || value === null) return UNKNOWN
  const status = fieldOf(value, 'status')
  const evaluatedAt = positiveInteger(fieldOf(value, 'evaluatedAt'))
  const factor = numberOf(fieldOf(value, 'effectiveFactor'))
  if (status === 'CURRENT') {
    const score = numberOf(fieldOf(value, 'score'))
    const windowEnd = positiveInteger(fieldOf(value, 'windowEnd'))
    const maxAgeMs = positiveInteger(fieldOf(value, 'maxAgeMs'))
    const consistent =
      score !== undefined &&
      score >= 0 &&
      score <= 1 &&
      windowEnd !== undefined &&
      evaluatedAt !== undefined &&
      maxAgeMs !== undefined &&
      windowEnd <= evaluatedAt &&
      evaluatedAt - windowEnd <= maxAgeMs &&
      factor === score
    return consistent ? { status: 'current', score, factor, evaluatedAt } : UNKNOWN
  }
  const reason = typeof status === 'string' ? NOT_CURRENT[status] : undefined
  if (reason === undefined) return UNKNOWN
  return { status: reason, score: undefined, factor: factor === 1 ? 1 : undefined, evaluatedAt }
}

/** A map of source names to the decimals among its values. */
const decimalsOf = (value: unknown): Map<string, number> =>
  new Map(
    entriesOf(value).flatMap(([name, raw]) => {
      const number = decimalOf(raw)
      return number === undefined ? [] : [[name, number] as const]
    }),
  )

/** A count: a whole number, zero or more. */
const countOf = (value: unknown): number | undefined => {
  const number = decimalOf(value)
  return number !== undefined && Number.isSafeInteger(number) && number >= 0 ? number : undefined
}

/** The detail of a REST snapshot. */
export function detailOf(snapshot: FusedSnapshot): SnapshotDetail {
  const confidence = decimalOf(snapshot.confidence)
  return {
    origin: typeof snapshot.quoteOrigin === 'string' ? (ORIGIN[snapshot.quoteOrigin] ?? 'unknown') : 'unknown',
    confidence: confidence !== undefined && confidence >= 0 && confidence <= 1 ? confidence : undefined,
    pricedSources: countOf(snapshot.connectedSourceCount),
    selectedSources: countOf(snapshot.selectedSourceCount),
    weights: decimalsOf(snapshot.sourceWeights),
    trust: decimalsOf(snapshot.sourceTrust),
    rollingTrust: new Map(entriesOf(snapshot.sourceRollingTrust).map(([name, raw]) => [name, rollingTrustOf(raw)])),
    exclusionTrust: exclusionTrustOf(snapshot.thresholds),
  }
}

/** The exclusion threshold the snapshot was fused with, 0–1. */
function exclusionTrustOf(thresholds: unknown): number | undefined {
  const value = new Map(entriesOf(thresholds)).get('exclusionTrust')
  const number = decimalOf(value)
  return number !== undefined && number >= 0 && number <= 1 ? number : undefined
}

export interface SourceComparisonRow {
  /** As the backend names it: `binance`, `okx`, … */
  name: string
  /** Its quote in this snapshot; undefined when it has none. */
  price: number | undefined
  /** Offset from the fused price in basis points. */
  offsetBps: number | undefined
  /** Effective weight, unnormalized. */
  weight: number | undefined
  /** Its weight as a share of the weights of the quoted sources, 0–1. */
  share: number | undefined
  state: 'adopted' | 'down-weighted' | 'excluded'
  /** Why it is excluded, in words. */
  excludedBecause: string | undefined
  rollingTrust: RollingTrust | undefined
}

export interface SourceComparison {
  rows: readonly SourceComparisonRow[]
  /** Highest minus lowest quote of this snapshot, and that as a percentage of the lowest. */
  spread: { absolute: number; percent: number } | undefined
}

/**
 * Each source of `quote` side by side: prices and offsets from the quote itself (a push or the REST
 * snapshot, so the spread comes from the same prices), weights and trust from the REST snapshot's detail.
 */
export function comparisonOf(quote: FusedQuote, detail: SnapshotDetail | undefined): SourceComparison {
  const priced = new Map(quote.sources.map((source) => [source.name, source]))
  const names = new Set([
    ...priced.keys(),
    ...quote.excluded,
    ...(detail?.weights.keys() ?? []),
    ...(detail?.rollingTrust.keys() ?? []),
  ])
  const pricedWeight = [...priced.keys()].reduce((sum, name) => sum + (detail?.weights.get(name) ?? 0), 0)
  const rows = [...names].toSorted().map((name): SourceComparisonRow => {
    const source = priced.get(name)
    const weight = detail?.weights.get(name)
    const trust = detail?.trust.get(name) ?? source?.trust
    const rollingTrust = detail?.rollingTrust.get(name)
    if (source === undefined) {
      const threshold = detail?.exclusionTrust
      const excludedBecause =
        trust !== undefined && threshold !== undefined && trust <= threshold
          ? `综合信任 ${trust.toFixed(2)}，不高于 ${String(threshold)}，未参与融合`
          : '这次快照没有它的报价'
      return {
        name,
        rollingTrust,
        price: undefined,
        offsetBps: undefined,
        weight,
        share: undefined,
        state: 'excluded',
        excludedBecause,
      }
    }
    return {
      name,
      rollingTrust,
      price: source.price,
      offsetBps: source.offsetBps,
      weight,
      share: weight !== undefined && pricedWeight > 0 ? weight / pricedWeight : undefined,
      state: source.state,
      excludedBecause: undefined,
    }
  })
  const prices = quote.sources.map((source) => source.price)
  const spread =
    prices.length < 2
      ? undefined
      : {
          absolute: Math.max(...prices) - Math.min(...prices),
          percent: ((Math.max(...prices) - Math.min(...prices)) / Math.min(...prices)) * 100,
        }
  return { rows, spread }
}
