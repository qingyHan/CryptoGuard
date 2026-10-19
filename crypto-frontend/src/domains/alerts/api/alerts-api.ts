import type { HttpClient } from '@/shared/lib/http'

import { alertEndpoints } from './endpoints'

/** A count is a non-negative whole number; the backend sends a JSON number (Long). */
function unreadCountOf(data: unknown): number {
  if (typeof data !== 'number' || !Number.isSafeInteger(data) || data < 0) {
    throw new TypeError('The unread count is not a non-negative whole number.')
  }
  return data
}

export function fetchUnreadCount(http: HttpClient, signal: AbortSignal): Promise<number> {
  return http.send(alertEndpoints.unreadCount, { signal, parse: unreadCountOf })
}
