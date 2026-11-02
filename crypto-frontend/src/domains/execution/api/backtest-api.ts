import type { HttpClient } from '@/shared/lib/http'

import {
  backtestBody,
  catalogueFrom,
  createdRunOf,
  recentRunsFrom,
  type BacktestDraft,
  type CatalogueEntry,
  type CreatedRun,
  type RecentRun,
} from '../model/backtest'
import { resultFrom, type RunResult } from '../model/result'
import { backtestEndpoints } from './endpoints'
import { BACKTEST_TIMEOUT_MS, RECENT_RUNS } from './refresh-policy'

export function fetchCatalogue(http: HttpClient, signal: AbortSignal): Promise<CatalogueEntry[]> {
  return http.send(backtestEndpoints.strategies, { signal, parse: catalogueFrom })
}

/** Runs a backtest; `signal` lets the page stop waiting (the backend still finishes and stores it). */
export function createRun(http: HttpClient, draft: BacktestDraft, signal: AbortSignal): Promise<CreatedRun> {
  return http.send(backtestEndpoints.createRun, {
    signal,
    timeoutMs: BACKTEST_TIMEOUT_MS,
    body: backtestBody(draft),
    parse: createdRunOf,
  })
}

export function fetchRun(http: HttpClient, runId: string, signal: AbortSignal): Promise<RunResult> {
  return http.send(backtestEndpoints.run, { signal, params: { runId }, parse: resultFrom })
}

export function fetchRecentRuns(http: HttpClient, signal: AbortSignal): Promise<RecentRun[]> {
  return http.send(backtestEndpoints.recentRuns, { signal, query: { limit: RECENT_RUNS }, parse: recentRunsFrom })
}
