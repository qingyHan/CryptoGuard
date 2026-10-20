import { describe, expect, it } from 'vitest'

import { candlesFrom } from '@/domains/market/model/candle'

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
