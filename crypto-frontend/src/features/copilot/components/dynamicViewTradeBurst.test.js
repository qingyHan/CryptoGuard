import { describe, expect, it } from 'vitest'
import {
  buildTradeRatioOption,
  buildTradeSummary,
  extractTrades,
  sortTradesByTimeDesc
} from './dynamicViewTradeBurst'

describe('dynamic view trade burst helpers', () => {
  const colors = { 'color-up': 'theme-up', 'color-down': 'theme-down' }
  const payload = {
    trades: [
      { price: 100, qty: 2, maker: false, eventTime: '2026-06-18T00:00:00Z' },
      { price: 99, qty: 1, m: true, time: '2026-06-18T00:02:00Z' },
      { price: 101, qty: 3, maker: false, T: '2026-06-18T00:01:00Z' }
    ]
  }

  it('extracts trades from object and array payloads', () => {
    expect(extractTrades(payload)).toEqual(payload.trades)
    expect(extractTrades(payload.trades)).toEqual(payload.trades)
    expect(extractTrades(null)).toEqual([])
  })

  it('sorts trades by newest observed timestamp first without mutating the source', () => {
    const sorted = sortTradesByTimeDesc(payload)

    expect(sorted.map((item) => item.price)).toEqual([99, 101, 100])
    expect(payload.trades.map((item) => item.price)).toEqual([100, 99, 101])
  })

  it('builds buy and sell volume summary from maker flags', () => {
    const summary = buildTradeSummary(payload)

    expect(summary.buyVolume).toBe(503)
    expect(summary.sellVolume).toBe(99)
    expect(summary.buyPct).toBeCloseTo(83.5548, 4)
    expect(summary.sellPct).toBeCloseTo(16.4452, 4)
    expect(buildTradeSummary(null)).toEqual({
      buyVolume: 0,
      sellVolume: 0,
      buyPct: 50,
      sellPct: 50
    })
  })

  it('builds active trade ratio pie option from a summary', () => {
    const option = buildTradeRatioOption({ buyVolume: 503, sellVolume: 99 }, colors)

    expect(option.backgroundColor).toBe('transparent')
    expect(option.tooltip).toEqual({ trigger: 'item' })
    expect(option.series[0]).toMatchObject({
      name: '主动成交构成',
      type: 'pie',
      radius: ['55%', '80%'],
      data: [
        { value: 503, name: 'BUY 主动买入', itemStyle: { color: 'theme-up' } },
        { value: 99, name: 'SELL 主动卖出', itemStyle: { color: 'theme-down' } }
      ]
    })
  })
})
