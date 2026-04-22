import { describe, expect, it } from 'vitest'
import { parseDateTime } from './datetime'

describe('datetime utils', () => {
  it('treats ISO strings without timezone as UTC instants', () => {
    const parsed = parseDateTime('2026-04-22T12:00:00')
    expect(parsed?.toISOString()).toBe('2026-04-22T12:00:00.000Z')
  })

  it('treats blank-zone date time strings with a space separator as UTC instants', () => {
    const parsed = parseDateTime('2026-04-22 12:00:00')
    expect(parsed?.toISOString()).toBe('2026-04-22T12:00:00.000Z')
  })

  it('treats LocalDateTime array payloads as UTC instants', () => {
    const parsed = parseDateTime([2026, 4, 22, 12, 0, 0, 0])
    expect(parsed?.toISOString()).toBe('2026-04-22T12:00:00.000Z')
  })

  it('keeps epoch timestamps working', () => {
    const parsed = parseDateTime(Date.parse('2026-04-22T00:00:00Z'))
    expect(parsed?.toISOString()).toBe('2026-04-22T00:00:00.000Z')
  })
})
