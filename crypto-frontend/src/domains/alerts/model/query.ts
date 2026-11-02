/**
 * Which alerts the workspace lists, as the address holds it: every condition applies as soon as it is
 * chosen, and paging and refreshing read only what the address says. Anything the address holds that
 * cannot be read falls back to its default instead of failing the page.
 */
import { normalizeSymbol } from '@/domains/market/model'

import { ALERT_TYPES, type AlertSeverity } from './alert'
import type { AlertLifecycle } from './record'

export type StatusFilter = AlertLifecycle | 'all'
export type ReadFilter = 'unread' | 'read'
/** How far back to look, by trigger time. */
export type SinceFilter = '1h' | '24h' | '7d'
export type AlertSort = 'trigger_time.desc' | 'trigger_time.asc' | 'severity.desc' | 'created_at.desc'

/** Rows per page; the backend serves at most 100. */
export const PAGE_SIZES = [20, 50, 100] as const
type PageSize = (typeof PAGE_SIZES)[number]

export interface AlertQuery {
  status: StatusFilter
  symbol: string | undefined
  type: (typeof ALERT_TYPES)[number] | undefined
  severity: AlertSeverity | undefined
  read: ReadFilter | undefined
  since: SinceFilter | undefined
  sort: AlertSort
  /** From 1. */
  page: number
  size: PageSize
}

/** The address as the route keeps it: text, read here. */
export interface AlertSearch {
  status?: string | undefined
  symbol?: string | undefined
  type?: string | undefined
  severity?: string | undefined
  read?: string | undefined
  since?: string | undefined
  sort?: string | undefined
  page?: string | undefined
  size?: string | undefined
}

/** The list opens on what is still to be handled. */
const DEFAULT_QUERY: AlertQuery = {
  status: 'open',
  symbol: undefined,
  type: undefined,
  severity: undefined,
  read: undefined,
  since: undefined,
  sort: 'trigger_time.desc',
  page: 1,
  size: 20,
}

const STATUSES: readonly StatusFilter[] = ['open', 'acked', 'resolved', 'all']
const SEVERITIES: readonly AlertSeverity[] = ['critical', 'high', 'medium', 'low']
const READS: readonly ReadFilter[] = ['unread', 'read']
const SINCES: readonly SinceFilter[] = ['1h', '24h', '7d']
const SORTS: readonly AlertSort[] = ['trigger_time.desc', 'trigger_time.asc', 'severity.desc', 'created_at.desc']

const oneOf = <T extends string>(choices: readonly T[], value: string | undefined): T | undefined =>
  choices.find((choice) => choice === value)

/** The query an address asks for. */
export function alertQueryOf(search: AlertSearch): AlertQuery {
  const page = Number(search.page)
  const size = Number(search.size)
  return {
    status: oneOf(STATUSES, search.status) ?? DEFAULT_QUERY.status,
    symbol: search.symbol === undefined ? undefined : normalizeSymbol(search.symbol),
    type: oneOf(ALERT_TYPES, search.type),
    severity: oneOf(SEVERITIES, search.severity),
    read: oneOf(READS, search.read),
    since: oneOf(SINCES, search.since),
    sort: oneOf(SORTS, search.sort) ?? DEFAULT_QUERY.sort,
    page: Number.isSafeInteger(page) && page >= 1 ? page : 1,
    size: PAGE_SIZES.find((choice) => choice === size) ?? DEFAULT_QUERY.size,
  }
}

/** The address for a query: defaults are left out, so the plain address is the default list. */
export function alertSearchOf(query: AlertQuery): AlertSearch {
  const differs = (key: keyof AlertQuery): boolean => query[key] !== DEFAULT_QUERY[key]
  return {
    status: differs('status') ? query.status : undefined,
    symbol: query.symbol,
    type: query.type,
    severity: query.severity,
    read: query.read,
    since: query.since,
    sort: differs('sort') ? query.sort : undefined,
    page: differs('page') ? String(query.page) : undefined,
    size: differs('size') ? String(query.size) : undefined,
  }
}

/** Whether any condition narrows the list beyond its lifecycle state. */
export const hasConditions = (query: AlertQuery): boolean =>
  query.symbol !== undefined ||
  query.type !== undefined ||
  query.severity !== undefined ||
  query.read !== undefined ||
  query.since !== undefined

const SINCE_MS: Readonly<Record<SinceFilter, number>> = { '1h': 3_600_000, '24h': 86_400_000, '7d': 604_800_000 }

/** UTC wall-clock text, as the backend's `startTime` reads it (no zone means UTC). */
const utcText = (at: number): string => new Date(at).toISOString().slice(0, 19)

const LIFECYCLE_PARAM: Readonly<Record<AlertLifecycle, string>> = { open: 'OPEN', acked: 'ACKED', resolved: 'RESOLVED' }

/**
 * The conditions as the backend's list parameters, without paging. `status` replaces the query's own
 * lifecycle state (to count each state under the same conditions); `now` anchors `since`.
 */
export function conditionParams(
  query: AlertQuery,
  now: number,
  status: StatusFilter = query.status,
): Readonly<Record<string, string>> {
  const params: Record<string, string> = {}
  if (status !== 'all') params['lifecycleStatus'] = LIFECYCLE_PARAM[status]
  if (query.symbol !== undefined) params['symbol'] = query.symbol
  if (query.type !== undefined) params['alertType'] = query.type
  if (query.severity !== undefined) params['severity'] = query.severity.toUpperCase()
  if (query.read !== undefined) params['isRead'] = query.read === 'read' ? 'true' : 'false'
  if (query.since !== undefined) params['startTime'] = utcText(now - SINCE_MS[query.since])
  return params
}

/** The page of the list: conditions, paging and order. */
export function pageParams(query: AlertQuery, now: number): Readonly<Record<string, string>> {
  const [orderBy = 'trigger_time', orderDirection = 'desc'] = query.sort.split('.')
  return {
    current: String(query.page),
    size: String(query.size),
    ...conditionParams(query, now),
    orderBy,
    orderDirection,
  }
}
