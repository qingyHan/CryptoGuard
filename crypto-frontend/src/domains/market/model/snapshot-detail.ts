/** What a REST fused snapshot says beyond the prices (see comparison.ts for how it is read). */

/** Where the headline price comes from (MarketRealtimeController `quoteOrigin`). */
export type QuoteOrigin = 'fused' | 'single-source' | 'historical' | 'unknown'

/**
 * A source's rolling trust as the collector judged it when it fused (Flink TrustScoreRollingJob,
 * collector qualifyRollingTrust):
 * - current: a valid score from a window that ended before the evaluation, within its maximum age;
 * - missing / invalid / future / stale / error: no usable score, for that reason; the engine then used
 *   the neutral factor 1, which is not a score;
 * - unknown: anything else, including a "current" that contradicts itself.
 */
export type RollingTrustStatus = 'current' | 'missing' | 'invalid' | 'future' | 'stale' | 'error' | 'unknown'

export interface RollingTrust {
  status: RollingTrustStatus
  /** 0–1; only for a current score. */
  score: number | undefined
  /** The factor the engine applied; the neutral 1 for a score it could not use. */
  factor: number | undefined
  /** When the collector judged it (epoch ms). */
  evaluatedAt: number | undefined
}

/** What the REST snapshot says beyond the prices; pushes do not carry it. */
export interface SnapshotDetail {
  origin: QuoteOrigin
  /** 0–1. */
  confidence: number | undefined
  /** Sources with a quote, and sources asked about. */
  pricedSources: number | undefined
  selectedSources: number | undefined
  /** Each source's effective weight, unnormalized. */
  weights: ReadonlyMap<string, number>
  /** Each source's combined trust, 0–1. */
  trust: ReadonlyMap<string, number>
  rollingTrust: ReadonlyMap<string, RollingTrust>
  /** The combined trust at or below which the engine dropped a source, as the snapshot says; unknown when it does not. */
  exclusionTrust: number | undefined
}
