import type { HttpClient } from '@/shared/lib/http'

import { alertEndpoints } from './endpoints'

/** 未读数量必须是非负安全整数；不合格响应不能被改为空或零。 */
function unreadCountOf(data: unknown): number {
  if (typeof data !== 'number' || !Number.isSafeInteger(data) || data < 0) {
    throw new TypeError('The unread count is not a non-negative whole number.')
  }
  return data
}

export function fetchUnreadCount(http: HttpClient, signal: AbortSignal): Promise<number> {
  return http.send(alertEndpoints.unreadCount, { signal, parse: unreadCountOf })
}
