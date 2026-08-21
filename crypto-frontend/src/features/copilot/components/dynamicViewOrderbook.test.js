import { describe, expect, it } from 'vitest'
import { buildDepthOption, buildDepthSummary, extractOrderbookSides } from './dynamicViewOrderbook'

describe('dynamic view orderbook helpers', () => {
  const colors = { 'color-up': 'theme-up', 'color-down': 'theme-down' }
  const payload = {
    bids: [
      [100, 2],
      [99, 3],
      [98, 1]
    ],
    asks: [
      [101, 4],
      [102, 2]
    ]
  }

  it('extracts bid and ask sides from payloads', () => {
    expect(extractOrderbookSides(payload)).toEqual({
      bids: payload.bids,
      asks: payload.asks
    })
    expect(extractOrderbookSides(null)).toEqual({ bids: [], asks: [] })
  })

  it('builds depth summary from the current best levels', () => {
    expect(buildDepthSummary(payload)).toMatchObject({
      midPrice: 100.5,
      bidTotal: 6,
      askTotal: 6,
      imbalance: 0
    })
    expect(buildDepthSummary({ bids: [], asks: payload.asks })).toBeNull()
  })

  it('builds cumulative bid and ask depth series', () => {
    const option = buildDepthOption(payload, colors)

    expect(option.backgroundColor).toBe('transparent')
    expect(option.xAxis.type).toBe('value')
    expect(option.series[0]).toMatchObject({
      name: '买单深度 (Bids)',
      type: 'line',
      step: 'end',
      data: [
        [98, 6],
        [99, 5],
        [100, 2]
      ]
    })
    expect(option.series[1]).toMatchObject({
      name: '卖单深度 (Asks)',
      type: 'line',
      step: 'start',
      data: [
        [101, 4],
        [102, 6]
      ]
    })
    expect(option.series[0].lineStyle.color).toBe('theme-up')
    expect(option.series[1].lineStyle.color).toBe('theme-down')
    expect(
      option.tooltip.formatter([
        { color: 'theme-up', seriesName: '买单深度 (Bids)', value: [100, 2] }
      ])
    ).toContain('价格 <strong>$100.00</strong>')
  })
})
