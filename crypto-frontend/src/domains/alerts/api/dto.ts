/** Readers for the alert responses the dashboard uses. */
import type { AlertSeverity, AlertStatistics, AlertSummary } from '../model/alert'

type Fields = Readonly<Record<string, unknown>>

const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

function countOf(record: Fields, key: string): number {
  const value = record[key]
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) {
    throw new TypeError(`The alert statistics have no count ${key}.`)
  }
  return value
}

/** GET /alerts/statistics: whole-store counts. A missing or unreadable count fails the read. */
export function alertStatisticsOf(data: unknown): AlertStatistics {
  if (!isRecord(data)) throw new TypeError('The alert statistics are not an object.')
  return {
    open: countOf(data, 'open_count'),
    critical: countOf(data, 'critical_count'),
    high: countOf(data, 'high_count'),
    unread: countOf(data, 'unread_count'),
    total: countOf(data, 'total_count'),
  }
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
    unread: row['isRead'] === false,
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
