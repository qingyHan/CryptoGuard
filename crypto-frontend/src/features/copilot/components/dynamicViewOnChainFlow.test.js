import { describe, expect, it } from 'vitest'
import {
  buildOnChainGraphOption,
  extractOnChainTransfers,
  formatCompactAddress
} from './dynamicViewOnChainFlow'

describe('dynamic view on-chain flow helpers', () => {
  const colors = {
    'color-brand-500': 'theme-brand',
    'color-cognition': 'theme-cognition',
    'color-text-primary': 'theme-primary',
    'color-text-secondary': 'theme-secondary',
    'color-text-tertiary': 'theme-tertiary',
    'color-border-strong': 'theme-border'
  }
  const payload = {
    transfers: [
      {
        fromAddress: '0x1234567890abcdef',
        toAddress: '0xabcdef1234567890',
        amount: 1234.56,
        asset: 'USDT',
        valueUsd: 4000000
      },
      {
        fromAddress: '0x1234567890abcdef',
        toAddress: '0xfeedfacecafebeef',
        amount: 2,
        asset: 'BTC',
        valueUsd: 10000000
      }
    ]
  }

  it('extracts transfers from object and array payloads', () => {
    expect(extractOnChainTransfers(payload)).toEqual(payload.transfers)
    expect(extractOnChainTransfers(payload.transfers)).toEqual(payload.transfers)
    expect(extractOnChainTransfers(null)).toEqual([])
  })

  it('formats wallet addresses for graph labels', () => {
    expect(formatCompactAddress(null)).toBe('-')
    expect(formatCompactAddress('0xabc')).toBe('0xabc')
    expect(formatCompactAddress('0x1234567890abcdef')).toBe('0x1234...cdef')
  })

  it('builds an empty graph title when transfers are unavailable', () => {
    expect(buildOnChainGraphOption(null, colors)).toEqual({
      title: { text: '暂无链上转移数据', textStyle: { color: 'theme-secondary' } }
    })
  })

  it('builds graph nodes and weighted transfer links', () => {
    const option = buildOnChainGraphOption(payload, colors)

    expect(option.backgroundColor).toBe('transparent')
    expect(option.series[0]).toMatchObject({
      type: 'graph',
      layout: 'force',
      roam: true,
      draggable: true
    })
    expect(option.series[0].data.map((node) => node.name)).toEqual([
      '0x1234...cdef',
      '0xabcd...7890',
      '0xfeed...beef'
    ])
    expect(option.series[0].data[0]).toMatchObject({
      value: '0x1234567890abcdef',
      category: 0,
      symbolSize: 35
    })
    expect(option.series[0].data[0].itemStyle.color).toBe('theme-brand')
    expect(option.series[0].links[0]).toMatchObject({
      source: '0x1234...cdef',
      target: '0xabcd...7890',
      value: '1,235 USDT',
      lineStyle: { width: 3, curveness: 0.15 }
    })
    expect(option.series[0].links[1].lineStyle.width).toBe(6)
    expect(option.tooltip.formatter({ dataType: 'edge', value: '1,235 USDT' })).toContain(
      '大额资金转移'
    )
    expect(
      option.tooltip.formatter({ dataType: 'node', data: { value: '0x1234567890abcdef' } })
    ).toContain('钱包地址')
  })
})
