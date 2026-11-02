/**
 * Synchronising the mapping centre with the exchanges' own catalogues (`POST /admin/symbols/sync`): the
 * backend fetches each exchange's listings for the chosen quote currencies, up to a limit per exchange,
 * and inserts or updates them. It knows three exchanges and caps the limit at 5000.
 */
import { countIn, isRecord, recordAt, textIn, type Fields } from '@/shared/lib/fields'

export const SYNC_EXCHANGES = [
  { value: 'okx', label: 'OKX' },
  { value: 'binance', label: 'Binance' },
  { value: 'bybit', label: 'Bybit' },
] as const

/** `binance` → `Binance`; an exchange the page does not know keeps its own name. */
export const exchangeLabel = (exchange: string): string =>
  SYNC_EXCHANGES.find((each) => each.value === exchange.toLowerCase())?.label ?? exchange

export const SYNC_LIMIT_MAX = 5000

export interface SyncDraft {
  exchanges: readonly string[]
  quoteCurrencies: readonly string[]
  /** As typed. */
  limit: string
}

export const DEFAULT_SYNC: SyncDraft = {
  exchanges: ['okx', 'binance', 'bybit'],
  quoteCurrencies: ['USDT', 'USDC'],
  limit: '2000',
}

export type SyncErrors = Partial<Record<keyof SyncDraft, string>>

export function syncErrors(draft: SyncDraft): SyncErrors {
  const errors: SyncErrors = {}
  if (draft.exchanges.length === 0) errors.exchanges = '请至少选择一个交易所'
  if (draft.quoteCurrencies.length === 0) errors.quoteCurrencies = '请至少选择一种计价货币'
  const limit = Number(draft.limit)
  if (!Number.isInteger(limit) || limit < 1 || limit > SYNC_LIMIT_MAX)
    errors.limit = `每个交易所的上限须为 1–${String(SYNC_LIMIT_MAX)} 的整数`
  return errors
}

export const syncBody = (draft: SyncDraft): Readonly<Record<string, unknown>> => ({
  exchanges: draft.exchanges,
  quoteCurrencies: draft.quoteCurrencies,
  limit: Number(draft.limit),
})

interface SyncCounts {
  inserted: number | undefined
  updated: number | undefined
  skipped: number | undefined
  invalid: number | undefined
}

export interface SyncOutcome extends SyncCounts {
  exchanges: readonly { exchange: string; total: number | undefined; error: string | undefined; counts: SyncCounts }[]
}

const countsOf = (fields: Fields): SyncCounts => ({
  inserted: countIn(fields, 'inserted'),
  updated: countIn(fields, 'updated'),
  skipped: countIn(fields, 'skipped'),
  invalid: countIn(fields, 'invalid'),
})

/** The sync's answer: the totals and, per exchange, its counts or why it failed. */
export function syncOutcomeFrom(data: unknown): SyncOutcome {
  if (!isRecord(data)) throw new TypeError('The sync answer is not an object.')
  const detail = recordAt(data, 'detail')
  return {
    ...countsOf(data),
    exchanges: Object.keys(detail).map((exchange) => {
      const fields = recordAt(detail, exchange)
      return { exchange, total: countIn(fields, 'total'), error: textIn(fields, 'error'), counts: countsOf(fields) }
    }),
  }
}
