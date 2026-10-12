import { describe, expect, it } from 'vitest'
import { parseSymbolConfigPage } from './symbolConfig'

describe('symbol pagination boundary', () => {
  it.each([null, [], 'row', 1, true].map((row) => [row]))(
    'rejects malformed records: %j',
    (row) => {
      expect(() => parseSymbolConfigPage({ records: [row], total: 1 })).toThrow()
    }
  )
  it.each([-1, 1.5, Number.MAX_SAFE_INTEGER + 1, null, '', ' ', true, 'invalid'])(
    'rejects invalid totals: %j',
    (total) => {
      expect(() => parseSymbolConfigPage({ records: [], total })).toThrow()
    }
  )
  it('normalizes a numeric string total without mutating the payload or losing fields', () => {
    const data = {
      records: [{ id: 1, symbol: 'BTC-USDT' }],
      total: '1',
      current: 1,
      extra: 'retained'
    }
    expect(parseSymbolConfigPage({ code: 200, data })).toEqual({ ...data, total: 1 })
    expect(data.total).toBe('1')
  })
  it('accepts a genuine empty result', () => {
    expect(parseSymbolConfigPage({ records: [], total: 0 })).toEqual({ records: [], total: 0 })
  })
})
