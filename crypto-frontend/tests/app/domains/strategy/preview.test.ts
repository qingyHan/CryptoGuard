import { describe, expect, it } from 'vitest'

import { previewOf } from '@/domains/strategy/model/preview'
import { sample } from '@test/fixtures/samples'

const data = (): unknown => {
  const { body } = sample('strategies/preview.whale')
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
}

describe('strategy preview [FR-42→M100]', () => {
  it('reads the count, the window, the times and whether the replay was complete', () => {
    expect(previewOf(data())).toMatchObject({
      symbol: 'BTC-USDT',
      hours: 6,
      bars: 17,
      hits: 3,
      complete: false,
      basis: '1m 收盘价回放，冷却 5 分钟',
    })
    expect(previewOf(data()).hitTimes[0]).toBe(Date.parse('2026-11-08T05:04:00Z'))
  })

  it('leaves the basis out when the backend gives none, and refuses data that is not an object or lacks a field', () => {
    const base = { symbol: 'BTC-USDT', hours: 6, bars: 1, hits: 0, complete: true, hitTimes: [] }
    expect(previewOf(base).basis).toBeUndefined()
    for (const broken of [
      null,
      'text',
      [],
      { ...base, symbol: undefined },
      { ...base, hours: 'six' },
      { ...base, bars: -1 },
    ]) {
      expect(() => previewOf(broken)).toThrow(TypeError)
    }
    expect(() => previewOf({ ...base, hitTimes: 'none' })).toThrow(TypeError)
  })

  it('refuses an answer without its counts, its completeness, or with a time that is not one', () => {
    expect(() => previewOf({ symbol: 'BTC-USDT', hours: 6, bars: 1, complete: true, hitTimes: [] })).toThrow(TypeError)
    expect(() => previewOf({ symbol: 'BTC-USDT', hours: 6, bars: 1, hits: 0, hitTimes: [] })).toThrow(TypeError)
    expect(() =>
      previewOf({ symbol: 'BTC-USDT', hours: 6, bars: 1, hits: 1, complete: true, hitTimes: ['soon'] }),
    ).toThrow(TypeError)
  })
})
