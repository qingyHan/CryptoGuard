import { describe, expect, it } from 'vitest'

import { alertTypeText } from '@/domains/alerts'
import { alertPageOf, alertStatisticsOf } from '@/domains/alerts/api/dto'
import { sample, type SampleName } from '@test/fixtures/samples'

function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : body
}

describe('alert statistics', () => {
  it('reads whole-store counts, not a page of alerts [B-D7-13→M39]', () => {
    expect(alertStatisticsOf(dataOf('alerts/statistics.ok'))).toEqual({
      open: 9,
      critical: 2,
      high: 3,
      unread: 6,
      total: 14,
    })
  })

  it('refuses counts that are missing, negative, fractional or not numbers [B-D7-08]', () => {
    const good = { open_count: 1, critical_count: 0, high_count: 0, unread_count: 1, total_count: 1 }
    expect(() => alertStatisticsOf({ ...good, unread_count: -1 })).toThrow(TypeError)
    expect(() => alertStatisticsOf({ ...good, unread_count: 1.5 })).toThrow(TypeError)
    expect(() => alertStatisticsOf({ ...good, unread_count: false })).toThrow(TypeError)
    expect(() => alertStatisticsOf({ ...good, open_count: undefined })).toThrow(TypeError)
    expect(() => alertStatisticsOf([])).toThrow(TypeError)
  })
})

describe('latest alerts', () => {
  it('reads each alert by its stable id, with severity, time, price and whether it was read', () => {
    expect(alertPageOf(dataOf('alerts/latest.ok'))).toEqual([
      {
        id: 'alert-1760753040000-22514184',
        type: 'WHALE_TRADE',
        symbol: 'SOL-USDT',
        severity: 'high',
        triggeredAt: Date.parse('2026-10-18T02:04:00Z'),
        price: 104.49,
        message: '[SOL 巨鲸交易监控] SOL-USDT最近1分钟成交额达到212097.63 USDT',
        unread: true,
      },
      {
        id: 'alert-1760752800000-77',
        type: 'RSI_OVERSOLD',
        symbol: 'BTC-USDT',
        severity: 'medium',
        triggeredAt: Date.parse('2026-10-18T02:00:00Z'),
        price: 67_400.5,
        message: 'RSI超卖：27.99，可能反弹',
        unread: false,
      },
    ])
  })

  it('leaves out rows it cannot read and keeps unknown fields unknown', () => {
    expect(
      alertPageOf({
        records: [
          { id: 9, message: '无类型', severity: 'URGENT', currentPrice: 0, triggerTime: 'soon', symbol: '' },
          { message: '没有 id' },
          null,
        ],
      }),
    ).toEqual([
      {
        id: '9',
        type: '',
        symbol: undefined,
        severity: undefined,
        triggeredAt: undefined,
        price: undefined,
        message: '无类型',
        unread: false,
      },
    ])
    expect(() => alertPageOf({ data: [] })).toThrow(TypeError)
  })

  it('names the alert types the backend raises and shows an unknown one as it is', () => {
    expect(alertTypeText('RSI_OVERSOLD')).toBe('RSI 超卖')
    expect(alertTypeText('PRICE_SPIKE')).toBe('价格暴涨')
    expect(alertTypeText('NEW_KIND')).toBe('NEW_KIND')
  })
})
