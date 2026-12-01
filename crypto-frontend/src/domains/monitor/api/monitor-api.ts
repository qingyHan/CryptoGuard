import type { HttpClient } from '@/shared/lib/http'

import { latencyFrom, type PipelineLatency } from '../model/latency'
import type { PipelineOverview } from '../model/pipeline'
import type { SourcesHealth } from '../model/sources'
import { pipelineOverviewOf, sourcesHealthOf } from './dto'
import { monitorEndpoints } from './endpoints'

export function fetchPipelineOverview(http: HttpClient, signal: AbortSignal): Promise<PipelineOverview> {
  return http.send(monitorEndpoints.overview, { signal, parse: pipelineOverviewOf })
}

export function fetchPipelineLatency(http: HttpClient, signal: AbortSignal): Promise<PipelineLatency> {
  return http.send(monitorEndpoints.latency, { signal, parse: latencyFrom })
}

export function fetchSourcesHealth(http: HttpClient, signal: AbortSignal): Promise<SourcesHealth> {
  return http.send(monitorEndpoints.sources, { signal, parse: sourcesHealthOf })
}
