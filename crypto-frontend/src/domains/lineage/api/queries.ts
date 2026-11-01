import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchLinks, fetchNodes, fetchSummary } from './lineage-api'

/** The lineage is runtime state: read every minute while the page is shown (not while hidden or refused). */
export const LINEAGE_REFRESH_MS = 60_000

const lineageKeys = {
  all: ['lineage'] as const,
  nodes: () => [...lineageKeys.all, 'nodes'] as const,
  links: () => [...lineageKeys.all, 'links'] as const,
  summary: () => [...lineageKeys.all, 'summary'] as const,
}

const interval = (polling: boolean): number | false => (polling ? LINEAGE_REFRESH_MS : false)

/** A failed read keeps the last answer (the page says how old it is) and is not retried before the next. */
const nodesQuery = (platform: Platform, polling: boolean) =>
  queryOptions({
    queryKey: lineageKeys.nodes(),
    queryFn: ({ signal }) => fetchNodes(clientOf(platform.transport), signal),
    refetchInterval: interval(polling),
    retry: false,
  })

const linksQuery = (platform: Platform, polling: boolean) =>
  queryOptions({
    queryKey: lineageKeys.links(),
    queryFn: ({ signal }) => fetchLinks(clientOf(platform.transport), signal),
    refetchInterval: interval(polling),
    retry: false,
  })

const summaryQuery = (platform: Platform, polling: boolean) =>
  queryOptions({
    queryKey: lineageKeys.summary(),
    queryFn: ({ signal }) => fetchSummary(clientOf(platform.transport), signal),
    refetchInterval: interval(polling),
    retry: false,
  })

export const lineageQueries = { nodes: nodesQuery, links: linksQuery, summary: summaryQuery }
