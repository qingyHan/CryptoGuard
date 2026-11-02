import type { HttpClient } from '@/shared/lib/http'

import {
  linksFrom,
  nodesFrom,
  summaryFrom,
  type LineageLink,
  type LineageNode,
  type LineageSummary,
} from '../model/graph'
import { lineageEndpoints } from './endpoints'

export function fetchNodes(http: HttpClient, signal: AbortSignal): Promise<LineageNode[]> {
  return http.send(lineageEndpoints.nodes, { signal, parse: nodesFrom })
}

export function fetchLinks(http: HttpClient, signal: AbortSignal): Promise<LineageLink[]> {
  return http.send(lineageEndpoints.links, { signal, parse: linksFrom })
}

export function fetchSummary(http: HttpClient, signal: AbortSignal): Promise<LineageSummary> {
  return http.send(lineageEndpoints.summary, { signal, parse: summaryFrom })
}
