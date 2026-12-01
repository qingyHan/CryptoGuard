import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchPipelineLatency, fetchPipelineOverview, fetchSourcesHealth } from './monitor-api'
import { MONITOR_REFRESH_MS, TREND_REFRESH_MS } from './refresh-policy'

const monitorKeys = {
  all: ['monitor'] as const,
  of: (name: string) => [...monitorKeys.all, name] as const,
}

/**
 * Every monitoring read fails on its own and keeps its last answer: TanStack Query keeps `data` when a
 * refetch fails, and the page shows the failure next to what it still has. Failures are not retried
 * between refreshes, so a broken source is not asked twice as often.
 */
const pipelineQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('pipeline'),
    queryFn: ({ signal }) => fetchPipelineOverview(clientOf(platform.transport), signal),
    refetchInterval: MONITOR_REFRESH_MS,
    retry: false,
  })

const latencyQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('latency'),
    queryFn: ({ signal }) => fetchPipelineLatency(clientOf(platform.transport), signal),
    refetchInterval: MONITOR_REFRESH_MS,
    retry: false,
  })

const sourcesQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('sources'),
    queryFn: ({ signal }) => fetchSourcesHealth(clientOf(platform.transport), signal),
    refetchInterval: MONITOR_REFRESH_MS,
    retry: false,
  })

const qualityQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('quality'),
    queryFn: ({ signal }) =>
      import('./quality-api').then(({ fetchQualitySnapshot }) =>
        fetchQualitySnapshot(clientOf(platform.transport), signal),
      ),
    refetchInterval: MONITOR_REFRESH_MS,
    retry: false,
  })

const incidentQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('incident'),
    queryFn: ({ signal }) =>
      import('./quality-api').then(({ fetchQualityIncident }) =>
        fetchQualityIncident(clientOf(platform.transport), signal),
      ),
    refetchInterval: MONITOR_REFRESH_MS,
    retry: false,
  })

const remediationQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('remediation'),
    queryFn: ({ signal }) =>
      import('./quality-api').then(({ fetchRemediation }) => fetchRemediation(clientOf(platform.transport), signal)),
    refetchInterval: MONITOR_REFRESH_MS,
    retry: false,
  })

const qualityTrendQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('quality-trend'),
    queryFn: ({ signal }) =>
      import('./quality-api').then(({ fetchQualityTrend }) => fetchQualityTrend(clientOf(platform.transport), signal)),
    refetchInterval: TREND_REFRESH_MS,
    retry: false,
  })

const coverageTrendQuery = (platform: Platform) =>
  queryOptions({
    queryKey: monitorKeys.of('coverage-trend'),
    queryFn: ({ signal }) =>
      import('./quality-api').then(({ fetchCoverageTrend }) =>
        fetchCoverageTrend(clientOf(platform.transport), signal),
      ),
    refetchInterval: TREND_REFRESH_MS,
    retry: false,
  })

export const monitorQueries = {
  pipeline: pipelineQuery,
  latency: latencyQuery,
  sources: sourcesQuery,
  quality: qualityQuery,
  incident: incidentQuery,
  remediation: remediationQuery,
  qualityTrend: qualityTrendQuery,
  coverageTrend: coverageTrendQuery,
}
