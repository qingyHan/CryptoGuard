import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import { useState } from 'react'

import { graphOf, lineageQueries, type LineageGraph, type LineageSummary } from '@/domains/lineage'
import { usePageRefusal } from '@/shared/lib/errors'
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

/**
 * The page's three reads, every minute while the page is shown. A refusal of any refuses the page (the
 * backend has one rule for all of `/lineage/**`), and only a refresh the reader starts after it, in which
 * all three succeed, lifts the refusal. A read that fails otherwise keeps its last answer, which the page dates.
 */
export function useLineage(platform: Platform): LineageView {
  // Not read on a timer while refused: the refusal of the previous render decides this render's timer.
  const [paused, setPaused] = useState(false)
  const nodes = useQuery(lineageQueries.nodes(platform, !paused))
  const links = useQuery(lineageQueries.links(platform, !paused))
  const summary = useQuery(lineageQueries.summary(platform, !paused))
  const reads: readonly UseQueryResult[] = [nodes, links, summary]
  const { denied, check } = usePageRefusal(reads)
  if (denied !== paused) setPaused(denied)

  const graph = denied || nodes.data === undefined ? undefined : graphOf(nodes.data, links.data ?? [])
  return {
    nodes,
    links,
    summary,
    graph,
    denied,
    refresh: () => {
      check()
      for (const read of reads) void read.refetch()
    },
  }
}
