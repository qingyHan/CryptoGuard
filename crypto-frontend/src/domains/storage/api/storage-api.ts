import type { HttpClient } from '@/shared/lib/http'

import { jobAnswerFrom, runBody, type LifecycleJob } from '../model/job'
import { overviewFrom, type StorageOverview } from '../model/overview'
import { policiesFrom, policyAnswerFrom, policyBody, type PolicyDraft, type RetentionPolicy } from '../model/policy'
import { trendFrom, type TrendDays, type TrendPoint } from '../model/trend'
import { storageEndpoints } from './endpoints'

/** A clean-up deletes from every enabled layer in turn: it may take longer than a read. */
const RUN_TIMEOUT_MS = 300_000

export function fetchOverview(http: HttpClient, signal: AbortSignal): Promise<StorageOverview> {
  return http.send(storageEndpoints.overview, { signal, parse: overviewFrom })
}

export function fetchTrend(http: HttpClient, days: TrendDays, signal: AbortSignal): Promise<TrendPoint[]> {
  return http.send(storageEndpoints.trend, { signal, query: { days }, parse: trendFrom })
}

export function fetchPolicies(http: HttpClient, signal: AbortSignal): Promise<RetentionPolicy[]> {
  return http.send(storageEndpoints.policies, { signal, parse: policiesFrom })
}

export function fetchJob(http: HttpClient, jobId: string, signal: AbortSignal): Promise<LifecycleJob> {
  return http.send(storageEndpoints.job, { signal, params: { jobId }, parse: jobAnswerFrom })
}

export function updatePolicy(http: HttpClient, policyId: number, draft: PolicyDraft): Promise<RetentionPolicy> {
  return http.send(storageEndpoints.updatePolicy, {
    params: { policyId },
    body: policyBody(draft),
    parse: policyAnswerFrom,
  })
}

export function runJob(http: HttpClient, dryRun: boolean): Promise<LifecycleJob> {
  return http.send(storageEndpoints.runJob, { body: runBody(dryRun), timeoutMs: RUN_TIMEOUT_MS, parse: jobAnswerFrom })
}
