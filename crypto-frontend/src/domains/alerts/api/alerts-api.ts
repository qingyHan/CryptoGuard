import type { HttpClient } from '@/shared/lib/http'

import type { AlertStatistics, AlertSummary } from '../model/alert'
import { alertPageOf, alertStatisticsOf } from './dto'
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

export function fetchAlertStatistics(http: HttpClient, signal: AbortSignal): Promise<AlertStatistics> {
  return http.send(alertEndpoints.statistics, { signal, parse: alertStatisticsOf })
}

/** The `size` most recently triggered alerts. */
export function fetchLatestAlerts(http: HttpClient, size: number, signal: AbortSignal): Promise<AlertSummary[]> {
  return http.send(alertEndpoints.list, {
    signal,
    query: { current: '1', size: String(size), orderBy: 'trigger_time', orderDirection: 'desc' },
    parse: alertPageOf,
  })
}
