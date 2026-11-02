/**
 * Quarantined trades: what the pipeline held back and why, read in pages of the newest and pushed as
 * they happen. The read uses the table's snake_case columns; a push uses the event's camelCase fields
 * and may carry snake_case ones as well, in which case a camelCase value — even 0 — wins.
 */
import { countIn, momentIn, numberIn, textIn, type Fields } from '@/shared/lib/fields'

import { reasonCodeOf } from './codes'

export interface QuarantineRow {
  /** Symbol, quarantine time, reason and exchange: one quarantined trade. */
  key: string
  symbol: string
  exchange: string | undefined
  sourceSymbol: string | undefined
  reasonCode: string | undefined
  reasonDetail: string | undefined
  stage: string | undefined
  dqScore: number | undefined
  latencyMs: number | undefined
  quarantinedAt: number | undefined
  eventTime: number | undefined
  tradeId: string | undefined
  side: string | undefined
  price: number | undefined
  quantity: number | undefined
  quoteQuantity: number | undefined
  /** Arrived by push rather than by the read. */
  live: boolean
}

/** What the page shows: a symbol, an exchange (lower case, as stored) and a reason, each optional. */
export interface DqQuery {
  symbol: string | undefined
  exchange: string | undefined
  reasonCode: string | undefined
}

/** Rows asked for, and the most kept with pushes laid over them. */
const ROW_LIMIT = 120

const keyOf = (row: Omit<QuarantineRow, 'key' | 'live'>): string =>
  [row.symbol, row.quarantinedAt ?? '', row.reasonCode ?? '', row.exchange ?? ''].join(':')

const textOf = (fields: Fields, ...names: readonly string[]): string | undefined => {
  const value = numberIn(fields, ...names)
  return value === undefined ? textIn(fields, ...names) : String(value)
}

function rowOf(
  fields: Fields,
  names: Readonly<Record<string, readonly string[]>>,
  live: boolean,
): QuarantineRow | undefined {
  const pick = (field: string): readonly string[] => names[field] ?? []
  const symbol = textIn(fields, ...pick('symbol'))
  if (symbol === undefined) return undefined
  const reason = textIn(fields, ...pick('reasonCode'))
  const row = {
    symbol,
    exchange: textIn(fields, ...pick('exchange'))?.toLowerCase(),
    sourceSymbol: textIn(fields, ...pick('sourceSymbol')),
    reasonCode: reason === undefined ? undefined : reasonCodeOf(reason),
    reasonDetail: textIn(fields, ...pick('reasonDetail')),
    stage: textIn(fields, ...pick('stage')),
    dqScore: numberIn(fields, ...pick('dqScore')),
    latencyMs: countIn(fields, ...pick('latencyMs')),
    quarantinedAt: momentIn(fields, ...pick('quarantinedAt')),
    eventTime: momentIn(fields, ...pick('eventTime')),
    tradeId: textOf(fields, ...pick('tradeId')),
    side: textIn(fields, ...pick('side')),
    price: numberIn(fields, ...pick('price')),
    quantity: numberIn(fields, ...pick('quantity')),
    quoteQuantity: numberIn(fields, ...pick('quoteQuantity')),
  }
  return { ...row, key: keyOf(row), live }
}

const READ_NAMES: Readonly<Record<string, readonly string[]>> = {
  symbol: ['std_symbol'],
  exchange: ['exchange'],
  sourceSymbol: ['source_symbol'],
  reasonCode: ['reason_code'],
  reasonDetail: ['reason_detail'],
  stage: ['stage'],
  dqScore: ['dq_score'],
  latencyMs: ['latency_ms'],
  quarantinedAt: ['quarantined_at'],
  eventTime: ['event_time'],
  tradeId: ['trade_id'],
  side: ['side'],
  price: ['price'],
  quantity: ['qty'],
  quoteQuantity: ['quote_qty'],
}

const PUSH_NAMES: Readonly<Record<string, readonly string[]>> = {
  symbol: ['stdSymbol', 'std_symbol'],
  exchange: ['sourceExchange', 'exchange'],
  sourceSymbol: ['sourceSymbol', 'source_symbol'],
  reasonCode: ['reasonCode', 'reason_code'],
  reasonDetail: ['reasonDetail', 'reason_detail'],
  stage: ['stage'],
  dqScore: ['dqScore', 'dq_score'],
  latencyMs: ['latencyMs', 'latency_ms'],
  quarantinedAt: ['quarantinedAt', 'quarantined_at'],
  eventTime: ['eventTime', 'event_time'],
  tradeId: ['tradeId', 'trade_id'],
  side: ['side'],
  price: ['price'],
  quantity: ['quantity', 'qty'],
  quoteQuantity: ['quoteQty', 'quote_qty'],
}

/** A row of the read; one without a symbol is left out. */
export const rowFromRead = (fields: Fields): QuarantineRow | undefined => rowOf(fields, READ_NAMES, false)

/** A pushed quarantine event (`DqRejectedTradeEvent`); one without a symbol is dropped. */
export const rowFromPush = (fields: Fields): QuarantineRow | undefined => rowOf(fields, PUSH_NAMES, true)

/** Whether a row meets the query: the same symbol, exchange (any case) and reason. */
export function matches(row: QuarantineRow, query: DqQuery): boolean {
  if (query.symbol !== undefined && row.symbol !== query.symbol) return false
  if (query.exchange !== undefined && row.exchange !== query.exchange.toLowerCase()) return false
  return query.reasonCode === undefined || row.reasonCode === query.reasonCode
}

/** The backend's parameters for a query; only conditions that are set are sent. */
export function requestParams(query: DqQuery): Readonly<Record<string, string>> {
  const params: Record<string, string> = { limit: String(ROW_LIMIT) }
  if (query.symbol !== undefined) params['symbol'] = query.symbol
  if (query.exchange !== undefined) params['exchange'] = query.exchange
  if (query.reasonCode !== undefined) params['reasonCode'] = query.reasonCode
  return params
}

/**
 * Pushed rows with read ones, newest quarantine first (a row without a time last): a pushed copy replaces
 * the read row of the same key, and a row read after a gap in the pushes still sorts by its own time;
 * at most `ROW_LIMIT`.
 */
export function mergeRows(read: readonly QuarantineRow[], pushed: readonly QuarantineRow[]): QuarantineRow[] {
  const keys = new Set(pushed.map((row) => row.key))
  return [...pushed, ...read.filter((row) => !keys.has(row.key))]
    .toSorted((a, b) => (b.quarantinedAt ?? Number.NEGATIVE_INFINITY) - (a.quarantinedAt ?? Number.NEGATIVE_INFINITY))
    .slice(0, ROW_LIMIT)
}

/** A pushed row on top of those pushed before it, each key once, at most `ROW_LIMIT`. */
export const withPushedRow = (pushed: readonly QuarantineRow[], row: QuarantineRow): QuarantineRow[] =>
  [row, ...pushed.filter((each) => each.key !== row.key)].slice(0, ROW_LIMIT)
