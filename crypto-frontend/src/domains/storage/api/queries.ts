import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { JOB_POLL_MS } from '../model/job'
import type { PolicyDraft } from '../model/policy'
import type { TrendDays } from '../model/trend'
import { fetchJob, fetchOverview, fetchPolicies, fetchTrend, runJob, updatePolicy } from './storage-api'

const storageKeys = {
  all: ['storage'] as const,
  overview: () => [...storageKeys.all, 'overview'] as const,
  trend: (days: TrendDays) => [...storageKeys.all, 'trend', days] as const,
  policies: () => [...storageKeys.all, 'policies'] as const,
  job: (jobId: string) => [...storageKeys.all, 'job', jobId] as const,
}

/**
 * The page's reads. Storage changes slowly and the backend samples it every five minutes, so nothing is
 * polled: the page is read when opened, on 「刷新」 and after every write. Failures are not retried.
 */
const overviewQuery = (platform: Platform) =>
  queryOptions({
    queryKey: storageKeys.overview(),
    queryFn: ({ signal }) => fetchOverview(clientOf(platform.transport), signal),
    retry: false,
  })

const trendQuery = (platform: Platform, days: TrendDays) =>
  queryOptions({
    queryKey: storageKeys.trend(days),
    queryFn: ({ signal }) => fetchTrend(clientOf(platform.transport), days, signal),
    retry: false,
  })

const policiesQuery = (platform: Platform) =>
  queryOptions({
    queryKey: storageKeys.policies(),
    queryFn: ({ signal }) => fetchPolicies(clientOf(platform.transport), signal),
    retry: false,
  })

/** A run still under way, asked about every few seconds until it is over (the caller stops asking). */
const jobQuery = (platform: Platform, jobId: string, following: boolean) =>
  queryOptions({
    queryKey: storageKeys.job(jobId),
    queryFn: ({ signal }) => fetchJob(clientOf(platform.transport), jobId, signal),
    refetchInterval: following ? JOB_POLL_MS : false,
    retry: false,
  })

export const storageQueries = {
  /** Every read of the page: each write reads them all again. */
  all: (): readonly ['storage'] => storageKeys.all,
  overview: overviewQuery,
  trend: trendQuery,
  policies: policiesQuery,
  job: jobQuery,
}

const updatePolicyMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ policyId, draft }: { policyId: number; draft: PolicyDraft }) =>
      updatePolicy(clientOf(platform.transport), policyId, draft),
  })

const runJobMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (dryRun: boolean) => runJob(clientOf(platform.transport), dryRun) })

export const storageMutations = { updatePolicy: updatePolicyMutation, runJob: runJobMutation }
