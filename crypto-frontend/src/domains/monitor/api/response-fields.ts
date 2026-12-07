import { isRecord, type Fields } from '@/shared/lib/fields'

export function recordOf(value: unknown, what: string): Fields {
  if (!isRecord(value)) throw new TypeError(`The ${what} response is not an object.`)
  return value
}

export const numberAt = (record: Fields, key: string): number | undefined => {
  const value = record[key]
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined
}

/** A count: a non-negative whole number. */
export const countAt = (record: Fields, key: string): number | undefined => {
  const value = numberAt(record, key)
  return value !== undefined && Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

/** A share, 0–1. */
export const shareAt = (record: Fields, key: string): number | undefined => {
  const value = numberAt(record, key)
  return value !== undefined && value >= 0 && value <= 1 ? value : undefined
}

/** An instant in epoch ms. */
export const instantAt = (record: Fields, key: string): number | undefined => {
  const value = numberAt(record, key)
  return value !== undefined && value > 0 ? value : undefined
}

export const stringAt = (record: Fields, key: string): string | undefined => {
  const value = record[key]
  return typeof value === 'string' ? value : undefined
}

export const booleanAt = (record: Fields, key: string): boolean | undefined => {
  const value = record[key]
  return typeof value === 'boolean' ? value : undefined
}

export const stringsAt = (record: Fields, key: string): string[] => {
  const value = record[key]
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string') : []
}
