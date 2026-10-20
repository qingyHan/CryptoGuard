/**
 * How the exchanges stand (backend SourceHealthEvidenceService): which ones are connected, how fresh
 * their heartbeat is, and how many of the tracked symbols have enough sources behind them.
 */

/**
 * - healthy: enough sources for nearly every symbol.
 * - degraded: too many symbols short of sources.
 * - starting: no symbol active yet.
 * - unknown: the evidence is missing, stale or from the future (the backend says it is not available).
 */
export type SourcesStatus = 'healthy' | 'degraded' | 'starting' | 'unknown'

export interface SourceConnection {
  /** As the backend names it: `binance`, `okx`, `bybit`. */
  name: string
  /** Undefined when the backend does not say. */
  connected: boolean | undefined
  /** The heartbeat is late. */
  stale: boolean | undefined
  /** How long ago the source was last heard from (ms). */
  lastSeenAgeMs: number | undefined
  /** Symbols the source is quoting. */
  activeSymbols: number | undefined
}

export interface SourcesHealth {
  status: SourcesStatus
  /** Share of active symbols backed by enough sources, 0–1. */
  coverage: number | undefined
  /** The coverage below which the backend calls the sources degraded, 0–1. */
  minHealthyCoverage: number | undefined
  healthySymbols: number | undefined
  degradedSymbols: number | undefined
  activeSymbols: number | undefined
  /** In name order. */
  connections: readonly SourceConnection[]
  /** When the evidence was gathered (epoch ms). */
  at: number | undefined
}

/** The backend's status, made `unknown` when it says its own evidence cannot be relied on. */
export function sourcesStatusOf(status: string | undefined, available: boolean | undefined): SourcesStatus {
  if (available === false) return 'unknown'
  switch (status?.toUpperCase() ?? '') {
    case 'HEALTHY':
      return 'healthy'
    case 'DEGRADED':
      return 'degraded'
    case 'STARTING':
      return 'starting'
    default:
      return 'unknown'
  }
}
