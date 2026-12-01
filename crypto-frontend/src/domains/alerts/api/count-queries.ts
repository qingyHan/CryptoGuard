import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { UNREAD_COUNT_REFRESH_MS } from './refresh-policy'
import { fetchUnreadCount } from './unread-count'

const UNREAD_COUNT_KEY = ['alerts', 'unread-count'] as const

/** 未读计数保持独立缓存键、刷新周期与取消信号；读取失败保留旧值，由调用方披露。 */
export const unreadAlertCountQuery = (
  platform: Platform,
): ReturnType<typeof queryOptions<number, Error, number, typeof UNREAD_COUNT_KEY>> =>
  queryOptions({
    queryKey: UNREAD_COUNT_KEY,
    queryFn: ({ signal }) => fetchUnreadCount(clientOf(platform.transport), signal),
    refetchInterval: UNREAD_COUNT_REFRESH_MS,
    retry: false,
  })
