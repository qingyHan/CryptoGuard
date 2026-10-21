/** Readers for the alert responses the dashboard uses. */
import type { AlertSeverity, AlertSummary } from '../model/alert'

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
