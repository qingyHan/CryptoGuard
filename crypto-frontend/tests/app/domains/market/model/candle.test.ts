import { describe, expect, it } from 'vitest'

import { candleContaining, candlesFrom, focusWindowOf } from '@/domains/market/model/candle'

const row = (minute: number, overrides: Record<string, unknown> = {}) => ({
  openTime: `2026-10-18T02:${String(minute).padStart(2, '0')}:00Z`,
  open: '100',
  high: '110',
  low: '95',
  close: '105',
  volume: '12.5',
  quoteVolume: '1300',
  trades: 42,
  ...overrides,
})

describe('candlesFrom', () => {
  it('reads the backend rows into candles, oldest first', () => {
    expect(candlesFrom([row(2), row(1, { close: '96', trades: undefined, volume: 12.5 })])).toEqual([
      {
        openTime: Date.parse('2026-10-18T02:01:00Z'),
        open: 100,
        high: 110,
        low: 95,
        close: 96,
        trades: undefined,
        volume: 12.5,
      },
      {
        openTime: Date.parse('2026-10-18T02:02:00Z'),
        open: 100,
        high: 110,
        low: 95,
        close: 105,
        trades: 42,
        volume: 12.5,
      },
    ])
  })

  it('keeps one candle per open time, the last one given', () => {
    expect(candlesFrom([row(1), row(1, { close: '108' })]).map((candle) => candle.close)).toEqual([108])
  })

  it('accepts epoch milliseconds for the open time', () => {
    expect(candlesFrom([row(0, { openTime: 1_760_752_800_000 })])[0]?.openTime).toBe(1_760_752_800_000)
  })

  it('drops rows it cannot read rather than the whole series', () => {
    const candles = candlesFrom([
      row(1),
      null,
      'candle',
      row(2, { openTime: 'yesterday' }),
      row(3, { close: 'n/a' }),
      row(4, { high: '90' }),
      row(5, { close: '120' }),
      row(6, { low: '0', open: '0', close: '0' }),
      row(7, { trades: -1 }),
    ])
    expect(candles.map((candle) => new Date(candle.openTime).getUTCMinutes())).toEqual([1, 7])
    expect(candles[1]?.trades).toBeUndefined()
  })
})

describe('a window around a moment [B-M7-08]', () => {
  it('centres on the candle that holds the moment, with fifty either side, as UTC instants', () => {
    const at = Date.parse('2026-09-18T10:20:00Z')
    const window = focusWindowOf(at, '1h')
    expect(window).toEqual({
      at,
      center: Date.parse('2026-09-18T10:00:00Z'),
      start: Date.parse('2026-09-16T08:00:00Z'),
      end: Date.parse('2026-09-20T12:00:00Z'),
      limit: 101,
    })
  })

  it.each([0, -1, Number.POSITIVE_INFINITY, Number.NaN, 1.5])('has no window for %s', (at) => {
    expect(focusWindowOf(at, '1h')).toBeUndefined()
  })

  it('finds the candle that holds a moment, not the nearest one', () => {
    const candles = candlesFrom([row(1), row(2), row(3)])
    const late = Date.parse('2026-10-18T02:01:50Z')
    expect(candleContaining(candles, late, '1m')?.openTime).toBe(Date.parse('2026-10-18T02:01:00Z'))
    expect(candleContaining(candles, Date.parse('2026-10-18T02:04:00Z'), '1m')).toBeUndefined()
  })
})
