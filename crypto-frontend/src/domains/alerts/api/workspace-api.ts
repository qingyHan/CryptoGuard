/** The alerts workspace's reads and actions. */
import type { HttpClient } from '@/shared/lib/http'

import type { BatchOutcome } from '../model/batch'
import type { NotificationOverview, NotificationRule } from '../model/notification'
import { conditionParams, pageParams, type AlertQuery } from '../model/query'
import { EXPIRY_DAYS, type AlertLifecycle, type AlertRecord } from '../model/record'
import {
  alertRecordOf,
  alertRecordPageOf,
  batchOutcomeOf,
  confirmedOf,
  emptyOf,
  overviewOf,
  pageTotalOf,
  purgedOf,
  retryOutcomeOf,
  ruleOf,
  rulesOf,
} from './dto'
import { alertEndpoints } from './endpoints'

/** The backend resolves at most this many alerts in one request (FR-03). */
const RESOLVE_BATCH = 200
/** Deliveries the routing overview lists. */
const OVERVIEW_DELIVERIES = 20

export function fetchAlertRecords(
  http: HttpClient,
  query: AlertQuery,
  now: number,
  signal: AbortSignal,
): Promise<{ total: number; records: AlertRecord[] }> {
  return http.send(alertEndpoints.list, { signal, query: pageParams(query, now), parse: alertRecordPageOf })
}

/** How many alerts each lifecycle state holds under the query's other conditions (one row each). */
export async function fetchLifecycleCounts(
  http: HttpClient,
  query: AlertQuery,
  now: number,
  signal: AbortSignal,
): Promise<Record<AlertLifecycle, number>> {
  const count = (status: AlertLifecycle): Promise<number> =>
    http.send(alertEndpoints.list, {
      signal,
      query: { current: '1', size: '1', ...conditionParams(query, now, status) },
      parse: pageTotalOf,
    })
  const [open, acked, resolved] = await Promise.all([count('open'), count('acked'), count('resolved')])
  return { open, acked, resolved }
}

export function fetchAlertRecord(http: HttpClient, recordId: number, signal: AbortSignal): Promise<AlertRecord> {
  return http.send(alertEndpoints.detail, { signal, params: { id: recordId }, parse: alertRecordOf })
}

export function acknowledgeAlert(http: HttpClient, recordId: number): Promise<undefined> {
  return http.send(alertEndpoints.markRead, { params: { id: recordId }, parse: emptyOf })
}

export function resolveAlert(http: HttpClient, recordId: number): Promise<undefined> {
  return http.send(alertEndpoints.resolve, { params: { id: recordId }, parse: emptyOf })
}

export function removeAlert(http: HttpClient, recordId: number): Promise<undefined> {
  return http.send(alertEndpoints.remove, { params: { id: recordId }, parse: emptyOf })
}

export function acknowledgeAlerts(http: HttpClient, recordIds: readonly number[]): Promise<BatchOutcome> {
  return http.send(alertEndpoints.batchRead, { body: recordIds, parse: batchOutcomeOf(recordIds.length) })
}

export function removeAlerts(http: HttpClient, recordIds: readonly number[]): Promise<BatchOutcome> {
  return http.send(alertEndpoints.batchRemove, { body: recordIds, parse: batchOutcomeOf(recordIds.length) })
}

/**
 * Resolves the alerts with the backend's batch resolve, up to 200 a request, and counts how many it
 * resolved; one it could not (gone, or not this user's) does not stop the others. A refused request
 * (signed out, no right, server down) fails the whole batch, as the other batch writes do.
 */
export async function resolveAlerts(http: HttpClient, recordIds: readonly number[]): Promise<BatchOutcome> {
  const chunks = Array.from({ length: Math.ceil(recordIds.length / RESOLVE_BATCH) }, (_, index) =>
    recordIds.slice(index * RESOLVE_BATCH, (index + 1) * RESOLVE_BATCH),
  )
  const succeeded = await chunks.reduce<Promise<number>>(async (done, chunk) => {
    const before = await done
    const outcome = await http.send(alertEndpoints.batchResolve, { body: chunk, parse: batchOutcomeOf(chunk.length) })
    return before + outcome.succeeded
  }, Promise.resolve(0))
  return { requested: recordIds.length, succeeded }
}

/** Deletes every record older than EXPIRY_DAYS; resolves how many went. */
export function purgeExpiredAlerts(http: HttpClient): Promise<number> {
  return http.send(alertEndpoints.purgeExpired, { query: { days: String(EXPIRY_DAYS) }, parse: purgedOf })
}

export function fetchNotificationOverview(http: HttpClient, signal: AbortSignal): Promise<NotificationOverview> {
  return http.send(alertEndpoints.notificationOverview, {
    signal,
    query: { limit: String(OVERVIEW_DELIVERIES) },
    parse: overviewOf,
  })
}

export function markNotificationRead(http: HttpClient, deliveryId: number): Promise<undefined> {
  return http.send(alertEndpoints.notificationRead, { params: { id: deliveryId }, parse: confirmedOf })
}

export function retryFailedNotifications(http: HttpClient): Promise<{ scanned: number; delivered: number }> {
  return http.send(alertEndpoints.retryFailedNotifications, {
    query: { limit: String(OVERVIEW_DELIVERIES) },
    parse: retryOutcomeOf,
  })
}

export function fetchNotificationRules(http: HttpClient, signal: AbortSignal): Promise<NotificationRule[]> {
  return http.send(alertEndpoints.notificationRules, { signal, parse: rulesOf })
}

/** Creates the rule, or updates it when it has an id; resolves the rule as the backend stored it. */
export function saveNotificationRule(http: HttpClient, rule: NotificationRule): Promise<NotificationRule> {
  return http.send(alertEndpoints.saveNotificationRule, {
    body: {
      ...(rule.id === undefined ? {} : { id: rule.id }),
      name: rule.name,
      symbolPattern: rule.symbolPattern,
      severityMin: rule.severityMin.toUpperCase(),
      channel: rule.channel,
      enabled: rule.enabled,
      quietHoursMuted: rule.quietHoursMuted,
      maxPerHour: rule.maxPerHour,
    },
    parse: ruleOf,
  })
}

export function removeNotificationRule(http: HttpClient, ruleId: number): Promise<undefined> {
  return http.send(alertEndpoints.removeNotificationRule, { params: { id: ruleId }, parse: emptyOf })
}
