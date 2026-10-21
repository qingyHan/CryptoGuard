/**
 * Reading the analysis responses field by field. The backend writes snake_case and camelCase names
 * for the same field, numbers as text now and then, and zone-less UTC times; a value that is not what
 * it should be is unknown (undefined), never a zero or a default made up here. Zero is a value.
 */

export type Fields = Readonly<Record<string, unknown>>

export const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/** The object under `name`, or an empty one. */
export const recordAt = (fields: Fields, name: string): Fields => {
  const value = fields[name]
  return isRecord(value) ? value : {}
}

/** The first of `names` that is present (not undefined or null). */
export function valueOf(fields: Fields, ...names: readonly string[]): unknown {
  for (const name of names) {
    const value = fields[name]
    if (value !== undefined && value !== null) return value
  }
  return undefined
}

/** A finite number, or text that is one; booleans, objects, empty text and Infinity are not. */
export function numberIn(fields: Fields, ...names: readonly string[]): number | undefined {
  const value = valueOf(fields, ...names)
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : undefined
}

/** A whole count, 0 or more. */
export function countIn(fields: Fields, ...names: readonly string[]): number | undefined {
  const value = numberIn(fields, ...names)
  return value !== undefined && Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

/** Non-empty text, trimmed. */
export function textIn(fields: Fields, ...names: readonly string[]): string | undefined {
  const value = valueOf(fields, ...names)
  if (typeof value !== 'string') return undefined
  const text = value.trim()
  return text === '' ? undefined : text
}

export function booleanIn(fields: Fields, ...names: readonly string[]): boolean | undefined {
  const value = valueOf(fields, ...names)
  return typeof value === 'boolean' ? value : undefined
}

/** The texts of a list; anything else in it is left out. */
export function textsIn(fields: Fields, name: string): string[] {
  const value = fields[name]
  return Array.isArray(value)
    ? value.flatMap((item: unknown) => (typeof item === 'string' && item.trim() !== '' ? [item.trim()] : []))
    : []
}

/** The records of a list; anything else in it is left out. */
export function recordsIn(fields: Fields, name: string): Fields[] {
  const value = fields[name]
  return Array.isArray(value) ? value.flatMap((item: unknown) => (isRecord(item) ? [item] : [])) : []
}

/** A time: epoch ms (or seconds), or ISO text where text without a zone means UTC. */
export function momentIn(fields: Fields, ...names: readonly string[]): number | undefined {
  const value = valueOf(fields, ...names)
  if (typeof value === 'number') {
    if (!Number.isFinite(value) || value <= 0) return undefined
    return value < 1e12 ? Math.round(value * 1000) : Math.round(value)
  }
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const text = value.trim().replace(' ', 'T')
  const zoned = /[zZ]$|[+-]\d{2}:?\d{2}$/.test(text) ? text : `${text}Z`
  const parsed = Date.parse(zoned)
  return Number.isNaN(parsed) ? undefined : parsed
}

/** A rate the backend writes as a percentage (0–100), as a share (0–1). */
export function percentShareIn(fields: Fields, ...names: readonly string[]): number | undefined {
  const value = numberIn(fields, ...names)
  return value === undefined ? undefined : value / 100
}
