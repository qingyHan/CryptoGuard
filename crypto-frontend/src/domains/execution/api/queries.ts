import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { jobActive, type BacktestDraft } from '../model/backtest'
import type { DebugBar, PaperDraft, PaperSnapshot } from '../model/paper'
import { cancelJob, fetchCatalogue, fetchJob, fetchRecentRuns, fetchRun, fetchRunTags, submitJob } from './backtest-api'
import {
  deletePaperAccount,
  feedDebugBar,
  feedRealtimeBar,
  fetchPaperAccount,
  fetchPaperAccounts,
  paperFromRun,
  startPaperAccount,
  stopPaperAccount,
} from './paper-api'
import { AUTO_ACCOUNT_REFRESH_MS, JOB_POLL_MS } from './refresh-policy'

const executionKeys = {
  all: ['execution'] as const,
  catalogue: () => [...executionKeys.all, 'catalogue'] as const,
  run: (runId: string) => [...executionKeys.all, 'run', runId] as const,
  runTags: (runId: string) => [...executionKeys.all, 'run-tags', runId] as const,
  recentRuns: () => [...executionKeys.all, 'recent-runs'] as const,
  job: (jobId: string) => [...executionKeys.all, 'job', jobId] as const,
  paper: (accountId: string) => [...executionKeys.all, 'paper', accountId] as const,
  paperAccounts: () => [...executionKeys.all, 'paper-accounts'] as const,
}

/** The strategies the engine runs; read once. */
const catalogueQuery = (platform: Platform) =>
  queryOptions({
    queryKey: executionKeys.catalogue(),
    queryFn: ({ signal }) => fetchCatalogue(clientOf(platform.transport), signal),
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  })

/** A run's result: it never changes once stored, so it is read once. */
const runQuery = (platform: Platform, runId: string) =>
  queryOptions({
    queryKey: executionKeys.run(runId),
    queryFn: ({ signal }) => fetchRun(clientOf(platform.transport), runId, signal),
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  })

/** A run's tags: written once with the run, so read once. */
const runTagsQuery = (platform: Platform, runId: string) =>
  queryOptions({
    queryKey: executionKeys.runTags(runId),
    queryFn: ({ signal }) => fetchRunTags(clientOf(platform.transport), runId, signal),
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  })

/** The recent runs; read when the page opens and after each new run. */
const recentRunsQuery = (platform: Platform) =>
  queryOptions({
    queryKey: executionKeys.recentRuns(),
    queryFn: ({ signal }) => fetchRecentRuns(clientOf(platform.transport), signal),
    retry: false,
  })

/** A backtest job: read every two seconds until it ends, including after a failed read. */
const jobQuery = (platform: Platform, jobId: string) =>
  queryOptions({
    queryKey: executionKeys.job(jobId),
    queryFn: ({ signal }) => fetchJob(clientOf(platform.transport), jobId, signal),
    refetchInterval: (query) => (query.state.data === undefined || jobActive(query.state.data) ? JOB_POLL_MS : false),
    retry: false,
  })

/**
 * A paper account. Read again every minute while the backend moves it on its own (REALTIME); an
 * account fed only by hand changes only when the page feeds it.
 */
const paperQuery = (platform: Platform, accountId: string) =>
  queryOptions({
    queryKey: executionKeys.paper(accountId),
    queryFn: ({ signal }) => fetchPaperAccount(clientOf(platform.transport), accountId, signal),
    refetchInterval: (query) => (query.state.data?.feedMode === 'REALTIME' ? AUTO_ACCOUNT_REFRESH_MS : false),
    retry: false,
  })

/** The reader's accounts; read when the page opens and again after a start, a stop or a delete. */
const paperAccountsQuery = (platform: Platform) =>
  queryOptions({
    queryKey: executionKeys.paperAccounts(),
    queryFn: ({ signal }) => fetchPaperAccounts(clientOf(platform.transport), signal),
    retry: false,
  })

export const executionQueries = {
  catalogue: catalogueQuery,
  run: runQuery,
  runTags: runTagsQuery,
  recentRuns: recentRunsQuery,
  recentRunsKey: executionKeys.recentRuns,
  job: jobQuery,
  jobKey: executionKeys.job,
  paper: paperQuery,
  paperKey: executionKeys.paper,
  paperAccounts: paperAccountsQuery,
  paperAccountsKey: executionKeys.paperAccounts,
}

const submitJobMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (draft: BacktestDraft) => submitJob(clientOf(platform.transport), draft) })

const cancelJobMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (jobId: string) => cancelJob(clientOf(platform.transport), jobId) })

const startPaperMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (draft: PaperDraft) => startPaperAccount(clientOf(platform.transport), draft) })

const paperFromRunMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (runId: string) => paperFromRun(clientOf(platform.transport), runId) })

/** A feed: the newest live bar, or a bar written by hand; the page passes the signal that ends it when left. */
type Feed =
  | { kind: 'realtime'; accountId: string; interval: string; signal: AbortSignal }
  | { kind: 'debug'; accountId: string; interval: string; bar: DebugBar; at: number; signal: AbortSignal }

const feedMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (feed: Feed): Promise<PaperSnapshot> =>
      feed.kind === 'realtime'
        ? feedRealtimeBar(clientOf(platform.transport), feed.accountId, feed.interval, feed.signal)
        : feedDebugBar(clientOf(platform.transport), feed.accountId, feed.bar, feed.interval, feed.at, feed.signal),
  })

const stopPaperMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (accountId: string) => stopPaperAccount(clientOf(platform.transport), accountId) })

const deletePaperMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (accountId: string) => deletePaperAccount(clientOf(platform.transport), accountId) })

export const executionMutations = {
  submitJob: submitJobMutation,
  cancelJob: cancelJobMutation,
  startPaper: startPaperMutation,
  stopPaper: stopPaperMutation,
  deletePaper: deletePaperMutation,
  paperFromRun: paperFromRunMutation,
  feed: feedMutation,
}
