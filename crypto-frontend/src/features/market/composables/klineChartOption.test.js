import { describe, expect, it } from 'vitest'
import {
  createKlineChartOption,
  formatKlinePrice,
  formatKlineTooltip,
  formatKlineVolume
} from './klineChartOption'

describe('klineChartOption', () => {
  it('formats prices and volumes by magnitude', () => {
    expect(formatKlinePrice(40150)).toBe('40,150.0')
    expect(formatKlinePrice(0.1234567)).toBe('0.123457')
    expect(formatKlineVolume(1_250_000)).toBe('1.25 M')
  })

  it('keeps candlestick and volume tooltip semantics', () => {
    const tooltip = formatKlineTooltip([
      { axisValue: '10:00', seriesName: 'K线', data: [0, 100, 101, 99, 102] },
      { axisValue: '10:00', seriesName: '成交量', data: { value: 1500 } }
    ])
    expect(tooltip).toContain('开: $100.00')
    expect(tooltip).toContain('成交量: 1.50 K 个')
  })

  it('uses runtime theme colors for the candle series', () => {
    const option = createKlineChartOption({ 'color-up': '#0a0', 'color-down': '#a00' })
    expect(option.series[0].itemStyle).toMatchObject({ color: '#0a0', color0: '#a00' })
    expect(option.xAxis).toHaveLength(2)
  })
})
