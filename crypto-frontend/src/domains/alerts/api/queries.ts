import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchAlertStatistics, fetchLatestAlerts, fetchUnreadCount } from './alerts-api'
import { ALERTS_REFRESH_MS, UNREAD_COUNT_REFRESH_MS } from './refresh-policy'

const alertKeys = {
  all: ['alerts'] as const,
  unreadCount: () => [...alertKeys.all, 'unread-count'] as const,
  statistics: () => [...alertKeys.all, 'statistics'] as const,
  latest: (size: number) => [...alertKeys.all, 'latest', size] as const,
}

/** Unread alerts across the store. A failed refresh keeps the last count; the caller says it is unconfirmed. */
const unreadCountQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.unreadCount(),
    queryFn: ({ signal }) => fetchUnreadCount(clientOf(platform.transport), signal),
    refetchInterval: UNREAD_COUNT_REFRESH_MS,
    retry: false,
  })

/** Whole-store counts by state and severity. */
const statisticsQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.statistics(),
    queryFn: ({ signal }) => fetchAlertStatistics(clientOf(platform.transport), signal),
    refetchInterval: ALERTS_REFRESH_MS,
    retry: false,
  })

/** The most recently triggered alerts. */
const latestQuery = (platform: Platform, size: number) =>
  queryOptions({
    queryKey: alertKeys.latest(size),
    queryFn: ({ signal }) => fetchLatestAlerts(clientOf(platform.transport), size, signal),
    refetchInterval: ALERTS_REFRESH_MS,
    retry: false,
  })

export const alertQueries = { unreadCount: unreadCountQuery, statistics: statisticsQuery, latest: latestQuery }
