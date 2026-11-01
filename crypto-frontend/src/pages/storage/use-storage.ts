import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import { useEffect, useRef, useState, type RefObject } from 'react'

import {
  storageQueries,
  type RetentionPolicy,
  type StorageOverview,
  type TrendDays,
  type TrendPoint,
} from '@/domains/storage'
import { isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

export interface StorageView {
  overview: UseQueryResult<StorageOverview>
  trend: UseQueryResult<TrendPoint[]>
  policies: UseQueryResult<RetentionPolicy[]>
  /** The account may not read storage governance: nothing is shown and nothing can be run. */
  denied: boolean
  /** The reads whose latest attempt failed (for other reasons than a refusal), by name. */
  failed: readonly string[]
  /** Every read failed: nothing at all could be read. */
  allFailed: boolean
  /** When the page was last refused; a run or save started before it is not trusted. */
  deniedAt: RefObject<number | undefined>
  refresh: () => void
}

const refusedAt = (read: UseQueryResult): number | undefined =>
  read.isError && isAccessDenied(read.error) ? read.errorUpdatedAt : undefined

/**
 * The page's three reads. A refusal of any refuses the page (the backend has one rule for all of storage
 * governance), and only a refresh started after it in which all three succeed lifts the refusal: one
 * read succeeding says nothing about the others. Other failures leave the rest of the page standing, with
 * the failed parts named.
 */
export function useStorage(platform: Platform, days: TrendDays): StorageView {
  const overview = useQuery(storageQueries.overview(platform))
  const trend = useQuery(storageQueries.trend(platform, days))
  const policies = useQuery(storageQueries.policies(platform))
  const reads = [overview, trend, policies]

  // A refusal is lifted only by a check started after it in which every read succeeds: a read that
  // succeeded in the same round as the refusal, or a later one that failed, proves nothing.
  const [refusal, setRefusal] = useState<number | undefined>(undefined)
  const [checkAt, setCheckAt] = useState<number | undefined>(undefined)
  const latestRefusal = Math.max(...reads.map((read) => refusedAt(read) ?? 0))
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
  // The latest refusal, kept after it is lifted: a write that was under way across it is still not trusted.
  const deniedAt = useRef<number | undefined>(undefined)
  useEffect(() => {
    if (refusal !== undefined) deniedAt.current = refusal
  }, [refusal])

  const named: readonly [string, UseQueryResult][] = [
    ['容量概览', overview],
    ['用量趋势', trend],
    ['生命周期策略', policies],
  ]
  const failed = named.filter(([, read]) => read.isError && !isAccessDenied(read.error)).map(([name]) => name)
  return {
    overview,
    trend,
    policies,
    denied,
    failed: denied ? [] : failed,
    allFailed: !denied && failed.length === named.length,
    deniedAt,
    refresh: () => {
      if (refusal !== undefined) setCheckAt(Date.now())
      for (const read of reads) void read.refetch()
    },
  }
}
