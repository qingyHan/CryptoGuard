import { describe, expect, it } from 'vitest'
import {
  getDynamicViewMeta,
  isChartBackedView,
  normalizeDynamicViewType
} from './dynamicViewRegistry'

describe('dynamic view registry', () => {
  it('keeps supported view metadata in one registry', () => {
    expect(getDynamicViewMeta('KLINE_TREND')).toMatchObject({
      name: 'K线趋势图',
      tagType: 'success',
      className: 'kline-trend'
    })
    expect(getDynamicViewMeta('ORDERBOOK_SNAPSHOT')).toMatchObject({
      name: '盘口深度图',
      tagType: 'warning',
      className: 'orderbook-snapshot'
    })
    expect(getDynamicViewMeta('SANDBOX_REPLAY')).toMatchObject({
      name: '反事实模拟沙箱',
      tagType: 'primary',
      className: 'sandbox-replay'
    })
  })

  it('normalizes unknown or blank view types to a fallback data board', () => {
    expect(normalizeDynamicViewType('')).toBe('UNKNOWN')
    expect(getDynamicViewMeta('UNKNOWN_TYPE')).toMatchObject({
      name: '量化数据看板',
      tagType: 'info',
      className: 'unknown-type'
    })
  })

  it('identifies views rendered by chart components', () => {
    expect(isChartBackedView('KLINE_TREND')).toBe(true)
    expect(isChartBackedView('ORDERBOOK_AREA')).toBe(true)
    expect(isChartBackedView('TRADE_BURST')).toBe(false)
    expect(isChartBackedView('UNKNOWN_TYPE')).toBe(false)
  })
})
