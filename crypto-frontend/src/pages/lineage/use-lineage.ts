import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import { useState } from 'react'

import { graphOf, lineageQueries, type LineageGraph, type LineageSummary } from '@/domains/lineage'
import { isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

export interface LineageView {
  nodes: UseQueryResult
  links: UseQueryResult
  summary: UseQueryResult<LineageSummary>
  /** The nodes with their links as last read; links that never arrived leave it without edges. */
  graph: LineageGraph | undefined
  /** The account may not read the lineage: nothing is shown and nothing is read on a timer. */
  denied: boolean
  refresh: () => void
}

const refusedAt = (read: UseQueryResult): number =>
  read.isError && isAccessDenied(read.error) ? read.errorUpdatedAt : 0

/**
 * The page's three reads, every minute while the page is shown. A refusal of any refuses the page (the
 * backend has one rule for all of `/lineage/**`), and only a refresh in which all three succeed after
 * it lifts the refusal. A read that fails otherwise keeps its last answer, which the page dates.
 */
export function useLineage(platform: Platform): LineageView {
  const [refusal, setRefusal] = useState<number | undefined>(undefined)
  const polling = refusal === undefined
  const nodes = useQuery(lineageQueries.nodes(platform, polling))
  const links = useQuery(lineageQueries.links(platform, polling))
  const summary = useQuery(lineageQueries.summary(platform, polling))
  const reads: readonly UseQueryResult[] = [nodes, links, summary]

  // A refusal is lifted only by a check started after it in which every read succeeds: a read that
  // succeeded in the same round as the refusal, or a later one that failed, proves nothing.
  const [checkAt, setCheckAt] = useState<number | undefined>(undefined)
  const latestRefusal = Math.max(...reads.map(refusedAt))
  if (latestRefusal > 0 && (refusal === undefined || latestRefusal > refusal)) setRefusal(latestRefusal)
  const lifted =
    refusal !== undefined &&
    checkAt !== undefined &&
    checkAt > refusal &&
    reads.every((read) => !read.isError && read.dataUpdatedAt >= checkAt)
  if (lifted) {
    setRefusal(undefined)
    setCheckAt(undefined)
  }
  const denied = refusal !== undefined && !lifted

  const graph = denied || nodes.data === undefined ? undefined : graphOf(nodes.data, links.data ?? [])
  return {
    nodes,
    links,
    summary,
    graph,
    denied,
    refresh: () => {
      if (refusal !== undefined) setCheckAt(Date.now())
      for (const read of reads) void read.refetch()
    },
  }
}
