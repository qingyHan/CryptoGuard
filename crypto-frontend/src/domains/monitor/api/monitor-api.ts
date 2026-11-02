import type { HttpClient } from '@/shared/lib/http'

import { latencyFrom, type PipelineLatency } from '../model/latency'
import type { PipelineOverview } from '../model/pipeline'
import type { QualityIncident, QualitySnapshot, Remediation, TrendPoint } from '../model/quality'
import type { SourcesHealth } from '../model/sources'
import {
  pipelineOverviewOf,
  qualityIncidentOf,
  qualitySnapshotOf,
  remediationOf,
  sourcesHealthOf,
  trendOf,
} from './dto'
import { monitorEndpoints } from './endpoints'

/** How many minutes of trend the dashboard shows. The backend keeps the limit within 10–500. */
const TREND_MINUTES = 60

export function fetchPipelineOverview(http: HttpClient, signal: AbortSignal): Promise<PipelineOverview> {
  return http.send(monitorEndpoints.overview, { signal, parse: pipelineOverviewOf })
}

export function fetchPipelineLatency(http: HttpClient, signal: AbortSignal): Promise<PipelineLatency> {
  return http.send(monitorEndpoints.latency, { signal, parse: latencyFrom })
}

export function fetchSourcesHealth(http: HttpClient, signal: AbortSignal): Promise<SourcesHealth> {
  return http.send(monitorEndpoints.sources, { signal, parse: sourcesHealthOf })
}

export function fetchQualitySnapshot(http: HttpClient, signal: AbortSignal): Promise<QualitySnapshot> {
  return http.send(monitorEndpoints.quality, { signal, parse: qualitySnapshotOf })
}

export function fetchQualityTrend(http: HttpClient, signal: AbortSignal): Promise<TrendPoint[]> {
  return http.send(monitorEndpoints.qualityTrend, {
    signal,
    query: { limit: String(TREND_MINUTES) },
    parse: trendOf('avg_score'),
  })
}

export function fetchCoverageTrend(http: HttpClient, signal: AbortSignal): Promise<TrendPoint[]> {
  return http.send(monitorEndpoints.sourcesTrend, {
    signal,
    query: { limit: String(TREND_MINUTES) },
    parse: trendOf('global_coverage'),
  })
}

export function fetchQualityIncident(http: HttpClient, signal: AbortSignal): Promise<QualityIncident> {
  return http.send(monitorEndpoints.incident, { signal, parse: qualityIncidentOf })
}

export function fetchRemediation(http: HttpClient, signal: AbortSignal): Promise<Remediation> {
  return http.send(monitorEndpoints.remediation, { signal, parse: remediationOf })
}
