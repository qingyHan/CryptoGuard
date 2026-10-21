import { http } from 'msw'
import { describe, expect, it } from 'vitest'

import { alertTypeText } from '@/domains/alerts'
import { fetchAlertBacklog } from '@/domains/alerts/api/alerts-api'
import { alertPageOf, pageTotalOf } from '@/domains/alerts/api/dto'
import { createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { answerTotal } from '@test/msw/alert-totals'
import { server } from '@test/msw/server'
import { sample, type SampleName } from '@test/fixtures/samples'

function client() {
  return createHttpClient({ session: createSession({ refresh: async () => null, channel: null, locks: null }) })
}

function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : body
}

describe('alert backlog', () => {
  it('counts the open backlog across the whole store from list totals, not from the 24-hour statistics [B-D7-13→M39]', async () => {
    const asked: string[] = []
    server.use(
      http.get('/api/alerts', ({ request }) => {
        asked.push(new URL(request.url).search)
        return answerTotal(request)
      }),
    )

    await expect(fetchAlertBacklog(client(), new AbortController().signal)).resolves.toEqual({
      total: 14,
      open: 9,
      critical: 2,
      high: 3,
    })
    expect(asked.toSorted()).toEqual(
      [
        '?current=1&size=1',
        '?current=1&size=1&lifecycleStatus=OPEN',
        '?current=1&size=1&lifecycleStatus=OPEN&severity=CRITICAL',
        '?current=1&size=1&lifecycleStatus=OPEN&severity=HIGH',
      ].toSorted(),
    )
  })

  it('refuses a total that is missing, negative, fractional or not a number', () => {
    expect(pageTotalOf({ total: 0, records: [] })).toBe(0)
    expect(() => pageTotalOf({ total: -1 })).toThrow(TypeError)
    expect(() => pageTotalOf({ total: 1.5 })).toThrow(TypeError)
    expect(() => pageTotalOf({ total: '3' })).toThrow(TypeError)
    expect(() => pageTotalOf({ records: [] })).toThrow(TypeError)
    expect(() => pageTotalOf([])).toThrow(TypeError)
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
