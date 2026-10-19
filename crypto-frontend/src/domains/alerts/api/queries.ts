import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchUnreadCount } from './alerts-api'
import { UNREAD_COUNT_REFRESH_MS } from './refresh-policy'

const alertKeys = {
  all: ['alerts'] as const,
  unreadCount: () => [...alertKeys.all, 'unread-count'] as const,
}

/** Unread alerts across the store. A failed refresh keeps the last count; the caller says it is unconfirmed. */
const unreadCountQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.unreadCount(),
    queryFn: ({ signal }) => fetchUnreadCount(clientOf(platform.transport), signal),
    refetchInterval: UNREAD_COUNT_REFRESH_MS,
    retry: false,
  })

export const alertQueries = { unreadCount: unreadCountQuery }
