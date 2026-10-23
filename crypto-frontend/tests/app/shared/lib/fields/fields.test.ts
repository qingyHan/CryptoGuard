import { describe, expect, it } from 'vitest'

import { countIn, momentIn, numberIn, textIn } from '@/shared/lib/fields'

describe('reading response fields', () => {
  it('reads times given as seconds, milliseconds, zoned or zone-less text, and nothing else', () => {
    expect(momentIn({ at: 1_760_000_000 }, 'at')).toBe(1_760_000_000_000)
    expect(momentIn({ at: 1_760_000_000_123 }, 'at')).toBe(1_760_000_000_123)
    expect(momentIn({ at: '2026-10-21 03:00:00' }, 'at')).toBe(Date.parse('2026-10-21T03:00:00Z'))
    expect(momentIn({ at: '2026-10-21T03:00:00+08:00' }, 'at')).toBe(Date.parse('2026-10-20T19:00:00Z'))
    for (const at of [0, -5, Number.NaN, '', 'later', true]) expect(momentIn({ at }, 'at')).toBeUndefined()
  })

  it('reads numbers, counts and text strictly', () => {
    expect(numberIn({ a: '1e999' }, 'a')).toBeUndefined()
    expect(numberIn({ a: null, b: 2 }, 'a', 'b')).toBe(2)
    expect(countIn({ a: 1.5 }, 'a')).toBeUndefined()
    expect(countIn({ a: -1 }, 'a')).toBeUndefined()
    expect(textIn({ a: '  ' }, 'a')).toBeUndefined()
    expect(textIn({ a: 7 }, 'a')).toBeUndefined()
  })
})
