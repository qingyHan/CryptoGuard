/** Readers for the alert responses: the dashboard's counts and latest alerts, and the alerts workspace. */
import type { AlertSeverity, AlertSummary } from '../model/alert'
import type { BatchOutcome } from '../model/batch'
import {
  RULE_CHANNELS,
  RULE_DEFAULTS,
  type Delivery,
  type DeliveryStatus,
  type NotificationOverview,
  type NotificationRule,
} from '../model/notification'
import { briefOf } from '../model/brief'
import type { AlertLifecycle, AlertRecord } from '../model/record'

type Fields = Readonly<Record<string, unknown>>

const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/**
 * GET /alerts with `size=1`: only the page's `total`, the number of alerts matching the query across the
 * whole store. A missing or unreadable total fails the read.
 */
export function pageTotalOf(data: unknown): number {
  const total = isRecord(data) ? data['total'] : undefined
  if (typeof total !== 'number' || !Number.isSafeInteger(total) || total < 0) {
    throw new TypeError('The alert page has no total.')
  }
  return total
}

const SEVERITIES: Readonly<Record<string, AlertSeverity>> = {
  CRITICAL: 'critical',
  HIGH: 'high',
  MEDIUM: 'medium',
  LOW: 'low',
}

const instantOf = (value: unknown): number | undefined => {
  if (typeof value !== 'string') return undefined
  const parsed = Date.parse(value)
  return Number.isNaN(parsed) ? undefined : parsed
}

function summaryOf(row: unknown): AlertSummary | undefined {
  if (!isRecord(row)) return undefined
  const id = row['alertId'] ?? row['id']
  const message = row['message']
  if ((typeof id !== 'string' && typeof id !== 'number') || typeof message !== 'string') return undefined
  const price = row['currentPrice']
  const severity = row['severity']
  const type = row['alertType']
  const symbol = row['symbol']
  return {
    id: String(id),
    type: typeof type === 'string' ? type : '',
    symbol: typeof symbol === 'string' && symbol !== '' ? symbol : undefined,
    severity: typeof severity === 'string' ? SEVERITIES[severity.toUpperCase()] : undefined,
    triggeredAt: instantOf(row['triggerTime']),
    price: typeof price === 'number' && Number.isFinite(price) && price > 0 ? price : undefined,
    message,
    // Unread unless the backend says it was read, as the workspace reads it (an absent flag is unread).
    unread: row['isRead'] !== true,
  }
}

/** GET /alerts: a page `{records}`. Rows that cannot be read are left out, not the whole page. */
export function alertPageOf(data: unknown): AlertSummary[] {
  if (!isRecord(data) || !Array.isArray(data['records'])) throw new TypeError('The alert page has no records.')
  return data['records'].flatMap((row: unknown) => {
    const summary = summaryOf(row)
    return summary === undefined ? [] : [summary]
  })
}

// The alerts workspace.

const LIFECYCLES: Readonly<Record<string, AlertLifecycle>> = { OPEN: 'open', ACKED: 'acked', RESOLVED: 'resolved' }

const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined

const finiteOf = (value: unknown): number | undefined =>
  typeof value === 'number' && Number.isFinite(value) ? value : undefined

const countOf = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0

/** An instant from ISO text or epoch milliseconds. */
function momentOf(value: unknown): number | undefined {
  if (typeof value === 'number') return Number.isFinite(value) && value > 0 ? value : undefined
  return instantOf(value)
}

/** An instant from zone-less text that means UTC (this backend's `LocalDateTime`), or from ISO text. */
function utcMomentOf(value: unknown): number | undefined {
  if (typeof value !== 'string') return momentOf(value)
  return instantOf(/(?:Z|[+-]\d\d:?\d\d)$/i.test(value) ? value : `${value}Z`)
}

const severityOf = (value: unknown): AlertSeverity | undefined =>
  typeof value === 'string' ? SEVERITIES[value.toUpperCase()] : undefined

/** One record of the workspace; one the actions could not address (no numeric id) fails the read. */
export function alertRecordOf(row: unknown): AlertRecord {
  if (!isRecord(row)) throw new TypeError('An alert record is not an object.')
  const recordId = row['id']
  if (typeof recordId !== 'number' || !Number.isSafeInteger(recordId) || recordId <= 0) {
    throw new TypeError('An alert record has no id.')
  }
  const metadata = isRecord(row['metadata']) ? row['metadata'] : {}
  const dedup = row['dedupCount'] ?? metadata['dedupCount']
  const price = finiteOf(row['currentPrice'])
  const lifecycle = typeof row['lifecycleStatus'] === 'string' ? LIFECYCLES[row['lifecycleStatus']] : undefined
  return {
    recordId,
    alertId: textOf(row['alertId']) ?? String(recordId),
    type: textOf(row['alertType']) ?? '',
    symbol: textOf(row['symbol']),
    severity: severityOf(row['severity']),
    lifecycle: lifecycle ?? 'open',
    unread: row['isRead'] !== true,
    message: typeof row['message'] === 'string' ? row['message'] : '',
    triggeredAt: momentOf(row['triggerTime']),
    price: price !== undefined && price > 0 ? price : undefined,
    changePercent: finiteOf(row['changePercent']),
    dedupCount: countOf(dedup) && dedup >= 1 ? dedup : 1,
    firstSeenAt: momentOf(row['firstSeenAt']),
    lastSeenAt: momentOf(row['lastSeenAt']),
    suppressedUntil: momentOf(row['suppressedUntil']),
    routingChannel: textOf(row['routingChannel']),
    sourceExchange: textOf(row['sourceExchange']),
    dqScore: finiteOf(row['dqScore']),
    metadata,
    brief: briefOf(metadata['brief']),
    explanation: textOf(metadata['explanation']),
  }
}

/** GET /alerts: `records` must be a list and `total` a count, or the page is not one. */
export function alertRecordPageOf(data: unknown): { total: number; records: AlertRecord[] } {
  if (!isRecord(data) || !Array.isArray(data['records'])) throw new TypeError('The alert page has no records.')
  return { total: pageTotalOf(data), records: data['records'].map(alertRecordOf) }
}

/**
 * The outcome of a batch of `requested` alerts: `total` must be what was asked for and `success` a count
 * no larger, or the backend's report cannot be trusted.
 */
export const batchOutcomeOf =
  (requested: number) =>
  (data: unknown): BatchOutcome => {
    const total = isRecord(data) ? data['total'] : undefined
    const success = isRecord(data) ? data['success'] : undefined
    if (total !== requested || !countOf(success) || success > requested) {
      throw new TypeError('The batch outcome is not valid.')
    }
    return { requested, succeeded: success }
  }

/** DELETE /alerts/expired: how many records were deleted. */
export function purgedOf(data: unknown): number {
  const deleted = isRecord(data) ? data['deleted'] : undefined
  if (!countOf(deleted)) throw new TypeError('The number of deleted alerts is missing.')
  return deleted
}

/** A write that answers with no data (`ApiResponse<Void>`): anything else is not the expected answer. */
export function emptyOf(data: unknown): undefined {
  if (data !== null && data !== undefined) throw new TypeError('The write answered with unexpected data.')
  return undefined
}

/** A write the notification endpoints confirm with `data: null`; an empty 204 is not a confirmation. */
export function confirmedOf(data: unknown): undefined {
  if (data !== null) throw new TypeError('The notification write was not confirmed.')
  return undefined
}

const DELIVERY_STATUSES: Readonly<Record<string, DeliveryStatus>> = {
  DELIVERED: 'delivered',
  PENDING: 'pending',
  FAILED: 'failed',
  DEAD_LETTER: 'dead-letter',
  SKIPPED: 'skipped',
  READ: 'read',
}

const countIn = (record: Fields, key: string): number => {
  const value = record[key]
  return countOf(value) ? value : 0
}

function deliveryOf(row: unknown): Delivery[] {
  if (!isRecord(row) || typeof row['id'] !== 'number') return []
  const status = typeof row['deliveryStatus'] === 'string' ? DELIVERY_STATUSES[row['deliveryStatus']] : undefined
  return [
    {
      id: row['id'],
      symbol: textOf(row['symbol']),
      severity: severityOf(row['severity']),
      status: status ?? 'unknown',
      channel: textOf(row['channel']) ?? '渠道未知',
      reason: textOf(row['routingReason']),
      createdAt: utcMomentOf(row['createdAt']),
    },
  ]
}

const textList = (value: unknown): string[] =>
  Array.isArray(value) ? value.flatMap((item: unknown) => (typeof item === 'string' && item !== '' ? [item] : [])) : []

const hourOf = (value: unknown, fallback: number): number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value < 24 ? value : fallback

/** GET /alerts/notifications/overview: an object with a `summary` object, or no overview at all. */
export function overviewOf(data: unknown): NotificationOverview {
  if (!isRecord(data) || !isRecord(data['summary'])) throw new TypeError('The routing overview has no summary.')
  const summary = data['summary']
  const rules: unknown[] = Array.isArray(data['rules']) ? data['rules'] : []
  const channels: unknown[] = Array.isArray(data['channels']) ? data['channels'] : []
  const deliveries: unknown[] = Array.isArray(data['deliveries']) ? data['deliveries'] : []
  const quiet = data['quietHours']
  const fatigue = data['fatigue']
  return {
    summary: {
      delivered: countIn(summary, 'recentDelivered'),
      failed: countIn(summary, 'recentFailed'),
      skipped: countIn(summary, 'recentSkipped'),
      pending: countIn(summary, 'recentPending'),
      unread: countIn(summary, 'unreadNotifications'),
      total: countIn(summary, 'recentTotal'),
      retryBacklog: countIn(summary, 'retryBacklog'),
      deadLettered:
        isRecord(summary) && countOf(summary['recentDeadLettered']) ? summary['recentDeadLettered'] : undefined,
    },
    subscriptions: textList(data['subscriptions']),
    channels: channels.flatMap((item) =>
      isRecord(item) && typeof item['channel'] === 'string'
        ? [{ channel: item['channel'], enabled: item['enabled'] === true, status: textOf(item['status']) ?? '未知' }]
        : [],
    ),
    ruleCount: rules.length,
    enabledRuleCount: rules.filter((rule) => isRecord(rule) && rule['enabled'] !== false).length,
    quietHours: isRecord(quiet)
      ? {
          enabled: quiet['enabled'] === true,
          active: quiet['active'] === true,
          startHourUtc: hourOf(quiet['startHourUtc'], 22),
          endHourUtc: hourOf(quiet['endHourUtc'], 7),
        }
      : undefined,
    fatiguedSymbols: isRecord(fatigue) ? textList(fatigue['fatiguedSymbols']) : [],
    deliveries: deliveries.flatMap(deliveryOf),
  }
}

/** POST /alerts/notifications/retry-failed: `delivered` of `scanned`, never more. */
export function retryOutcomeOf(data: unknown): { scanned: number; delivered: number } {
  const scanned = isRecord(data) ? data['scanned'] : undefined
  const delivered = isRecord(data) ? data['delivered'] : undefined
  if (!countOf(scanned) || !countOf(delivered) || delivered > scanned) {
    throw new TypeError('The retry outcome is not valid.')
  }
  return { scanned, delivered }
}

/** A routing rule as the backend stores it; a rule without an id or a name cannot be shown. */
export function ruleOf(data: unknown): NotificationRule {
  if (!isRecord(data) || typeof data['id'] !== 'number' || typeof data['name'] !== 'string') {
    throw new TypeError('A routing rule has no id or name.')
  }
  const channel = RULE_CHANNELS.find((each) => each === data['channel'])
  const perHour = data['maxPerHour']
  return {
    id: data['id'],
    name: data['name'],
    symbolPattern: textOf(data['symbolPattern']) ?? RULE_DEFAULTS.symbolPattern,
    severityMin: severityOf(data['severityMin']) ?? RULE_DEFAULTS.severityMin,
    channel: channel ?? RULE_DEFAULTS.channel,
    enabled: data['enabled'] !== false,
    quietHoursMuted: data['quietHoursMuted'] !== false,
    maxPerHour: typeof perHour === 'number' && Number.isSafeInteger(perHour) ? perHour : RULE_DEFAULTS.maxPerHour,
  }
}

/** GET /alerts/notifications/rules: a list of rules. */
export function rulesOf(data: unknown): NotificationRule[] {
  if (!Array.isArray(data)) throw new TypeError('The routing rules are not a list.')
  return data.map(ruleOf)
}
