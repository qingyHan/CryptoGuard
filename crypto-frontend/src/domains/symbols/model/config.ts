/**
 * The pairs the platform is configured for (`symbol_config`): whether each is enabled, whether it is
 * collected, its price range and precision. A page of them is checked strictly: rows that are not
 * objects or a total that is not a whole count make the page unusable rather than half shown.
 */
import { booleanIn, countIn, isRecord, momentIn, numberIn, textIn, type Fields } from '@/shared/lib/fields'

export interface SymbolConfig {
  id: number
  symbol: string
  displayName: string | undefined
  baseCurrency: string | undefined
  quoteCurrency: string | undefined
  /** Enabled for the platform; unknown when the backend stores none. */
  isActive: boolean | undefined
  /** Collected by the collector. */
  collectEnabled: boolean | undefined
  minPrice: number | undefined
  maxPrice: number | undefined
  pricePrecision: number | undefined
  createdAt: number | undefined
}

export interface SymbolPage {
  total: number
  rows: readonly SymbolConfig[]
}

/** A configured pair; one without an id or a symbol cannot be acted on and is left out. */
export function symbolConfigFrom(fields: Fields): SymbolConfig | undefined {
  const id = countIn(fields, 'id')
  const symbol = textIn(fields, 'symbol')
  if (id === undefined || symbol === undefined) return undefined
  return {
    id,
    symbol,
    displayName: textIn(fields, 'displayName'),
    baseCurrency: textIn(fields, 'baseCurrency'),
    quoteCurrency: textIn(fields, 'quoteCurrency'),
    isActive: booleanIn(fields, 'isActive'),
    collectEnabled: booleanIn(fields, 'collectEnabled'),
    minPrice: numberIn(fields, 'minPrice'),
    maxPrice: numberIn(fields, 'maxPrice'),
    pricePrecision: countIn(fields, 'pricePrecision'),
    createdAt: momentIn(fields, 'createdAt'),
  }
}

/** A total as the backend sends it: a whole number, or text that is one; nothing else. */
function totalOf(value: unknown): number | undefined {
  if (typeof value === 'number') return Number.isSafeInteger(value) && value >= 0 ? value : undefined
  if (typeof value !== 'string' || !/^\d+$/.test(value.trim())) return undefined
  const total = Number(value.trim())
  return Number.isSafeInteger(total) ? total : undefined
}

/** `GET /symbol-config/page`: `records` a list of objects and `total` a whole count, or the page is broken. */
export function symbolPageFrom(data: unknown): SymbolPage {
  if (!isRecord(data)) throw new TypeError('The symbol page is not an object.')
  const records = data['records']
  if (!Array.isArray(records) || !records.every(isRecord)) {
    throw new TypeError('The symbol page records are not a list of objects.')
  }
  const total = totalOf(data['total'])
  if (total === undefined) throw new TypeError('The symbol page total is not a whole count.')
  return { total, rows: records.flatMap((row) => symbolConfigFrom(row) ?? []) }
}

/** `GET /symbol-config/collectable`: how many pairs are enabled and collected. */
export function collectableCountFrom(data: unknown): number {
  if (!Array.isArray(data) || !data.every(isRecord)) throw new TypeError('The collectable pairs are not a list.')
  return data.length
}
