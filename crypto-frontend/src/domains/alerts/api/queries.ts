import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchAlertBacklog, fetchLatestAlerts, fetchUnreadCount } from './alerts-api'
import { ALERTS_REFRESH_MS, UNREAD_COUNT_REFRESH_MS } from './refresh-policy'

const alertKeys = {
  all: ['alerts'] as const,
  unreadCount: () => [...alertKeys.all, 'unread-count'] as const,
  backlog: () => [...alertKeys.all, 'backlog'] as const,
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

/** The open backlog across the whole store, with its critical and high part. */
const backlogQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.backlog(),
    queryFn: ({ signal }) => fetchAlertBacklog(clientOf(platform.transport), signal),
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

export const alertQueries = { unreadCount: unreadCountQuery, backlog: backlogQuery, latest: latestQuery }
