import type { HttpClient } from '@/shared/lib/http'

import {
  backtestBody,
  backtestJobOf,
  catalogueFrom,
  recentRunsFrom,
  type BacktestDraft,
  type BacktestJob,
  type CatalogueEntry,
  type RecentRun,
} from '../model/backtest'
import { resultFrom, type RunResult } from '../model/result'
import { runTagsFrom, type RunTag } from '../model/run-tags'
import { backtestEndpoints } from './endpoints'
import { RECENT_RUNS } from './refresh-policy'

export function fetchCatalogue(http: HttpClient, signal: AbortSignal): Promise<CatalogueEntry[]> {
  return http.send(backtestEndpoints.strategies, { signal, parse: catalogueFrom })
}

/** Submits a backtest; the backend answers at once with the queued job and runs it on its own. */
export function submitJob(http: HttpClient, draft: BacktestDraft): Promise<BacktestJob> {
  return http.send(backtestEndpoints.submitJob, { body: backtestBody(draft), parse: backtestJobOf })
}

export function fetchJob(http: HttpClient, jobId: string, signal: AbortSignal): Promise<BacktestJob> {
  return http.send(backtestEndpoints.job, { signal, params: { jobId }, parse: backtestJobOf })
}

export function cancelJob(http: HttpClient, jobId: string): Promise<BacktestJob> {
  return http.send(backtestEndpoints.cancelJob, { params: { jobId }, parse: backtestJobOf })
}

export function fetchRun(http: HttpClient, runId: string, signal: AbortSignal): Promise<RunResult> {
  return http.send(backtestEndpoints.run, { signal, params: { runId }, parse: resultFrom })
}

export function fetchRunTags(http: HttpClient, runId: string, signal: AbortSignal): Promise<readonly RunTag[]> {
  return http.send(backtestEndpoints.runTags, { signal, params: { runId }, parse: (data) => runTagsFrom(runId, data) })
}

export function fetchRecentRuns(http: HttpClient, signal: AbortSignal): Promise<RecentRun[]> {
  return http.send(backtestEndpoints.recentRuns, { signal, query: { limit: RECENT_RUNS }, parse: recentRunsFrom })
}
