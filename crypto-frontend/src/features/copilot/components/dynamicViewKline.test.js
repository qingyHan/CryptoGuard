import { describe, expect, it } from 'vitest'
import { buildKlineOption, buildKlineSummary, extractKlines } from './dynamicViewKline'

describe('dynamic view kline helpers', () => {
  const colors = {
    'color-up': 'theme-up',
    'color-down': 'theme-down',
    'color-cognition': 'theme-cognition',
    'color-bg-elevated': 'theme-surface'
  }
  const objectPayload = {
    interval: '5m',
    klines: [
      { openTime: '2026-06-18T00:00:00', open: 100, high: 110, low: 95, close: 105, volume: 12 },
      { openTime: '2026-06-18T00:05:00', open: 105, high: 120, low: 101, close: 115, volume: 18 },
      { openTime: '2026-06-18T00:10:00', open: 115, high: 118, low: 108, close: 110, volume: 8 }
    ]
  }

  it('extracts klines from object and array payloads', () => {
    expect(extractKlines(objectPayload)).toHaveLength(3)
    expect(extractKlines(objectPayload.klines)).toHaveLength(3)
    expect(extractKlines(null)).toEqual([])
  })

  it('builds summary without depending on Vue component state', () => {
    expect(buildKlineSummary(objectPayload)).toMatchObject({
      change: 4.761904761904762,
      high: 120,
      low: 95,
      interval: '5m'
    })
  })

  it('builds candlestick and volume series for chart rendering', () => {
    const option = buildKlineOption(objectPayload, colors)

    expect(option.backgroundColor).toBe('transparent')
    expect(option.xAxis[0].data).toEqual(['06-18 00:00', '06-18 00:05', '06-18 00:10'])
    expect(option.series[0].type).toBe('candlestick')
    expect(option.series[0].data).toEqual([
      [100, 105, 95, 110],
      [105, 115, 101, 120],
      [115, 110, 108, 118]
    ])
    expect(option.series[0].markLine.data[0].label.formatter).toBe('预警点位')
    expect(option.series[0].itemStyle).toMatchObject({
      color: 'theme-up',
      color0: 'theme-down'
    })
    expect(option.series[1]).toMatchObject({
      name: '成交量',
      type: 'bar',
      data: [12, 18, 8]
    })
  })
})
