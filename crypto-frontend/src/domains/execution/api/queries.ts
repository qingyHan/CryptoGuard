import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { BacktestDraft } from '../model/backtest'
import { createRun, fetchCatalogue, fetchRecentRuns, fetchRun } from './backtest-api'

const executionKeys = {
  all: ['execution'] as const,
  catalogue: () => [...executionKeys.all, 'catalogue'] as const,
  run: (runId: string) => [...executionKeys.all, 'run', runId] as const,
  recentRuns: () => [...executionKeys.all, 'recent-runs'] as const,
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

/** The recent runs; read when the page opens and after each new run. */
const recentRunsQuery = (platform: Platform) =>
  queryOptions({
    queryKey: executionKeys.recentRuns(),
    queryFn: ({ signal }) => fetchRecentRuns(clientOf(platform.transport), signal),
    retry: false,
  })

export const executionQueries = {
  catalogue: catalogueQuery,
  run: runQuery,
  recentRuns: recentRunsQuery,
  recentRunsKey: executionKeys.recentRuns,
}

/** Runs a backtest; the page passes the signal that ends the wait when it is left. */
const createRunMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ draft, signal }: { draft: BacktestDraft; signal: AbortSignal }) =>
      createRun(clientOf(platform.transport), draft, signal),
  })

export const executionMutations = { createRun: createRunMutation }
