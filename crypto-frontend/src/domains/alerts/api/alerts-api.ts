import type { HttpClient } from '@/shared/lib/http'

import type { AlertBacklog, AlertSummary } from '../model/alert'
import { alertPageOf, pageTotalOf } from './dto'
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

/** How many alerts in the whole store match `conditions`: one row is asked for, only the total is read. */
function countAlerts(
  http: HttpClient,
  conditions: Readonly<Record<string, string>>,
  signal: AbortSignal,
): Promise<number> {
  return http.send(alertEndpoints.list, {
    signal,
    query: { current: '1', size: '1', ...conditions },
    parse: pageTotalOf,
  })
}

/** The open backlog across the whole store, read as four totals of the alert list. */
export async function fetchAlertBacklog(http: HttpClient, signal: AbortSignal): Promise<AlertBacklog> {
  const [total, open, critical, high] = await Promise.all([
    countAlerts(http, {}, signal),
    countAlerts(http, { lifecycleStatus: 'OPEN' }, signal),
    countAlerts(http, { lifecycleStatus: 'OPEN', severity: 'CRITICAL' }, signal),
    countAlerts(http, { lifecycleStatus: 'OPEN', severity: 'HIGH' }, signal),
  ])
  return { total, open, critical, high }
}

/** The `size` most recently triggered alerts. */
export function fetchLatestAlerts(http: HttpClient, size: number, signal: AbortSignal): Promise<AlertSummary[]> {
  return http.send(alertEndpoints.list, {
    signal,
    query: { current: '1', size: String(size), orderBy: 'trigger_time', orderDirection: 'desc' },
    parse: alertPageOf,
  })
}
