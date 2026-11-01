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
 * governance), and only a refresh in which all three succeed after it lifts the refusal: one read
 * succeeding says nothing about the others. Other failures leave the rest of the page standing, with the
 * failed parts named.
 */
export function useStorage(platform: Platform, days: TrendDays): StorageView {
  const overview = useQuery(storageQueries.overview(platform))
  const trend = useQuery(storageQueries.trend(platform, days))
  const policies = useQuery(storageQueries.policies(platform))
  const reads = [overview, trend, policies]

  const latestRefusal = Math.max(...reads.map((read) => refusedAt(read) ?? 0))
  const [refusal, setRefusal] = useState<number | undefined>(undefined)
  if (latestRefusal > 0 && (refusal === undefined || latestRefusal > refusal)) setRefusal(latestRefusal)
  const denied = refusal !== undefined && reads.some((read) => read.dataUpdatedAt <= refusal)
  const deniedAt = useRef<number | undefined>(undefined)
  useEffect(() => {
    deniedAt.current = refusal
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
      for (const read of reads) void read.refetch()
    },
  }
}
