/**
 * A configured pair as the form holds it, checked before anything is sent: the pair and its two
 * currencies are required, prices are non-negative with the lower not above the upper, and the price
 * precision is a whole number of decimals (0–8). The backend still has the last word: before a new pair
 * is saved it is checked against the mapping centre, whose reason is shown when it refuses.
 */
import { normalizeSymbol, partsOf } from '@/domains/market/model'

import type { Candidate } from './candidate'
import type { SymbolConfig } from './config'

export interface SymbolDraft {
  symbol: string
  baseCurrency: string
  quoteCurrency: string
  displayName: string
  isActive: boolean
  collectEnabled: boolean
  /** As typed: empty means no limit. */
  minPrice: string
  maxPrice: string
  pricePrecision: string
}

export type SymbolDraftErrors = Partial<Record<keyof SymbolDraft, string>>

export const EMPTY_DRAFT: SymbolDraft = {
  symbol: '',
  baseCurrency: '',
  quoteCurrency: '',
  displayName: '',
  isActive: true,
  collectEnabled: true,
  minPrice: '',
  maxPrice: '',
  pricePrecision: '2',
}

const PRECISION_MAX = 8

/** The form for an existing pair. */
export const draftOf = (config: SymbolConfig): SymbolDraft => ({
  symbol: config.symbol,
  baseCurrency: config.baseCurrency ?? '',
  quoteCurrency: config.quoteCurrency ?? '',
  displayName: config.displayName ?? '',
  isActive: config.isActive ?? false,
  collectEnabled: config.collectEnabled ?? false,
  minPrice: config.minPrice === undefined ? '' : String(config.minPrice),
  maxPrice: config.maxPrice === undefined ? '' : String(config.maxPrice),
  pricePrecision: config.pricePrecision === undefined ? '' : String(config.pricePrecision),
})

/**
 * The form filled from a candidate: its pair and currencies replace what was there (a currency the
 * candidate leaves out is read from its pair, never kept from a previous one), the display name only
 * when empty.
 */
export function draftFromCandidate(draft: SymbolDraft, candidate: Candidate): SymbolDraft {
  const parts = partsOf(candidate.symbol)
  return {
    ...draft,
    symbol: candidate.symbol,
    baseCurrency: candidate.baseCurrency ?? parts.base,
    quoteCurrency: candidate.quoteCurrency ?? parts.quote,
    displayName: draft.displayName.trim() === '' ? candidate.symbol : draft.displayName,
  }
}

const priceOf = (text: string): number | undefined => (text.trim() === '' ? undefined : Number(text))

export function draftErrors(draft: SymbolDraft): SymbolDraftErrors {
  const errors: SymbolDraftErrors = {}
  if (draft.symbol.trim() === '') errors.symbol = '请输入交易对符号'
  else if (normalizeSymbol(draft.symbol) === undefined) errors.symbol = '交易对格式应为 BTC-USDT'
  if (draft.baseCurrency.trim() === '') errors.baseCurrency = '请输入基础货币'
  if (draft.quoteCurrency.trim() === '') errors.quoteCurrency = '请输入计价货币'
  const min = priceOf(draft.minPrice)
  const max = priceOf(draft.maxPrice)
  if (min !== undefined && !(Number.isFinite(min) && min >= 0)) errors.minPrice = '最小价格须为非负数'
  if (max !== undefined && !(Number.isFinite(max) && max >= 0)) errors.maxPrice = '最大价格须为非负数'
  if (
    errors.minPrice === undefined &&
    errors.maxPrice === undefined &&
    min !== undefined &&
    max !== undefined &&
    min > max
  )
    errors.maxPrice = '最小价格不能大于最大价格'
  const precision = Number(draft.pricePrecision)
  if (draft.pricePrecision.trim() === '' || !Number.isInteger(precision) || precision < 0 || precision > PRECISION_MAX)
    errors.pricePrecision = `价格精度须为 0–${String(PRECISION_MAX)} 的整数`
  return errors
}

/** The body of `POST /symbol-config` and `PUT /symbol-config/{id}`: the pair normalised, currencies upper case. */
export function draftBody(draft: SymbolDraft): Readonly<Record<string, unknown>> {
  return {
    symbol: normalizeSymbol(draft.symbol) ?? draft.symbol.trim(),
    baseCurrency: draft.baseCurrency.trim().toUpperCase(),
    quoteCurrency: draft.quoteCurrency.trim().toUpperCase(),
    displayName: draft.displayName.trim() === '' ? null : draft.displayName.trim(),
    isActive: draft.isActive,
    collectEnabled: draft.collectEnabled,
    minPrice: priceOf(draft.minPrice) ?? null,
    maxPrice: priceOf(draft.maxPrice) ?? null,
    pricePrecision: Number(draft.pricePrecision),
  }
}

/** The step of the price fields: one unit of the last decimal the precision allows. */
export function priceStep(pricePrecision: string): string {
  const precision = Number(pricePrecision)
  return Number.isInteger(precision) && precision >= 0 && precision <= PRECISION_MAX
    ? (1 / 10 ** precision).toFixed(precision)
    : 'any'
}
