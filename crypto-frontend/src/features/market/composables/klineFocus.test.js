import { describe, expect, it } from 'vitest'
import { focusedCandleIndex, klineFocusWindow } from './klineFocus'

describe('historical K-line focus', () => {
  it('queries a fixed UTC window and identifies the containing candle, not the nearest gap', () => {
    const at = Date.parse('2026-09-18T10:00:30Z')
    const focus = klineFocusWindow(String(at), '1m')
    expect(focus).toMatchObject({
      startTime: '2026-09-18T09:10:00.000Z',
      endTime: '2026-09-18T10:50:00.000Z',
      limit: 101
    })
    expect(focusedCandleIndex([{ openTime: '2026-09-18 10:00:00' }], focus)).toBe(0)
    expect(focusedCandleIndex([{ openTime: '2026-09-18 09:59:00' }], focus)).toBe(-1)
  })
  it.each([null, '', false, -1, Infinity, 'invalid'])('rejects invalid targets %s', (at) => {
    expect(klineFocusWindow(at, '1m')).toBeNull()
  })
})
