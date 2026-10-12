import { describe, expect, it } from 'vitest'
import {
  buildKlineOption,
  buildKlineSummary,
  extractKlines,
  qualifyKlines
} from './dynamicViewKline'
import { formatMonthDayTime } from '@/utils/datetime'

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
    expect(option.grid).toEqual([
      expect.objectContaining({ left: 64, right: 12 }),
      expect.objectContaining({ left: 64, right: 12 })
    ])
    expect(option.xAxis[0].data).toEqual(
      objectPayload.klines.map((row) => formatMonthDayTime(`${row.openTime}Z`))
    )
    expect(option.series[0].type).toBe('candlestick')
    expect(option.series[0].data).toEqual([
      [100, 105, 95, 110],
      [105, 115, 101, 120],
      [115, 110, 108, 118]
    ])
    // 普通行情快照没有预警时间，不能把窗口中点伪装成预警发生位置。
    expect(option.series[0].markLine).toBeUndefined()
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

  it.each([
    { close: null },
    { open: '' },
    { high: true },
    { low: Infinity },
    { openTime: undefined },
    { openTime: 'not-a-date' },
    { high: 99 },
    { low: 106 },
    { close: 0 },
    { volume: -1 }
  ])('rejects the whole evidence window for an invalid row %j', (changes) => {
    const payload = {
      klines: [objectPayload.klines[0], { ...objectPayload.klines[1], ...changes }]
    }
    expect(qualifyKlines(payload).status).toBe('invalid')
    expect(buildKlineSummary(payload)).toBeNull()
    expect(buildKlineOption(payload).series[0].data).toEqual([])
  })

  it('rejects duplicate timestamps instead of silently dropping evidence', () => {
    expect(qualifyKlines([objectPayload.klines[0], objectPayload.klines[0]]).status).toBe('invalid')
  })

  it('renders the Java descending snake_case contract in chronological order without mutation', () => {
    const klines = objectPayload.klines
      .map(({ openTime, ...row }) => Object.freeze({ ...row, open_time: openTime }))
      .reverse()
    Object.freeze(klines)
    expect(buildKlineSummary(klines).change).toBeCloseTo(4.7619047619)
    expect(buildKlineOption(klines).series[0].data[0]).toEqual([100, 105, 95, 110])
    expect(klines[0].close).toBe(110)
  })

  it('keeps unknown volume distinct from measured zero and accepts the tuple contract', () => {
    const payload = [
      [1781740800000, '100', '110', '95', '105', null],
      [1781741100000, 105, 120, 101, 115, 0]
    ]
    expect(qualifyKlines(payload)).toMatchObject({ status: 'valid', missingVolumeCount: 1 })
    expect(buildKlineOption(payload).series[1].data).toEqual([null, 0])
    expect(buildKlineSummary(payload).high).toBe(120)
  })

  it('distinguishes explicit empty evidence from malformed payloads', () => {
    expect(qualifyKlines({ klines: [] }).status).toBe('empty')
    expect(qualifyKlines({ klines: 'bad' }).status).toBe('invalid')
  })
})
