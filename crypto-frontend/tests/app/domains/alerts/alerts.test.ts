import { QueryClient, QueryObserver } from '@tanstack/react-query'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { createPlatform } from '@/app/platform'
import { alertTypeText, unreadAlertCountQuery } from '@/domains/alerts'
import { fetchAlertBacklog } from '@/domains/alerts/api/alerts-api'
import { fetchUnreadCount } from '@/domains/alerts/api/unread-count'
import { alertPageOf, pageTotalOf } from '@/domains/alerts/api/dto'
import { ApiError, createHttpClient } from '@/shared/lib/http'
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

  it('leaves out rows it cannot read and keeps unknown fields unknown; no read flag is unread', () => {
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
        // No read flag: unread, as the baseline marks rows whose `isRead` is falsy, and as the workspace reads it.
        unread: true,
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

/** Answers the unread count with `body`, as the backend would write it, and reads it. */
async function read(body: Record<string, unknown>): Promise<unknown> {
  server.use(http.get('/api/alerts/unread/count', () => Response.json(body)))
  return fetchUnreadCount(client(), new AbortController().signal)
}

describe('unread count', () => {
  it('reads the non-negative whole number in the envelope [A-R7-28]', async () => {
    await expect(read({ code: 200, message: 'Success', data: 12 })).resolves.toBe(12)
    await expect(read({ code: 200, message: 'Success', data: 0 })).resolves.toBe(0)
  })

  it.each([
    ['business code 204', { code: 204, message: 'No Content' }],
    ['business code 401', { code: 401, message: '认证失败，请重新登录' }],
    ['business code 403', { code: 403, message: '权限不足' }],
    ['business code 500', { code: 500, message: '服务内部错误' }],
    ['a count as text', { code: 200, message: 'Success', data: '12' }],
    ['a negative count', { code: 200, message: 'Success', data: -1 }],
    ['a fractional count', { code: 200, message: 'Success', data: 1.5 }],
    ['no count', { code: 200, message: 'Success', data: null }],
    ['a true value', { code: 200, message: 'Success', data: true }],
  ])('refuses %s [A-R7-28]', async (_label, body) => {
    await expect(read(body)).rejects.toBeInstanceOf(ApiError)
  })

  it('refuses the legacy {count: "12"} shape and a count wrapped in an object [A-W7-26→M69]', async () => {
    await expect(read({ count: '12' })).rejects.toBeInstanceOf(ApiError)
    await expect(read({ code: 200, message: 'Success', data: { count: 12 } })).rejects.toBeInstanceOf(ApiError)
  })

  it('keeps the answer to the newest read when an older read answers after it [A-W7-24]', async () => {
    let releaseOlder: (() => void) | undefined
    const older = new Promise<void>((resolve) => {
      releaseOlder = resolve
    })
    let calls = 0
    server.use(
      http.get('/api/alerts/unread/count', async () => {
        calls += 1
        if (calls === 2) {
          await older
          return HttpResponse.json({ code: 200, message: 'Success', data: 5 })
        }
        return HttpResponse.json({ code: 200, message: 'Success', data: calls === 1 ? 3 : 12 })
      }),
    )
    const queryClient = new QueryClient()
    const platform = createPlatform(queryClient, { channel: null, locks: null })
    const query = unreadAlertCountQuery(platform)
    expect(query.queryKey).toEqual(['alerts', 'unread-count'])
    const observer = new QueryObserver(queryClient, { ...query, refetchInterval: false })
    const stop = observer.subscribe(() => undefined)
    await vi.waitFor(() => expect(queryClient.getQueryData(query.queryKey)).toBe(3))

    // An older read is still out when a newer one starts; the newer one answers first.
    void queryClient.refetchQueries({ queryKey: query.queryKey })
    await vi.waitFor(() => expect(calls).toBe(2))
    await queryClient.refetchQueries({ queryKey: query.queryKey })
    expect(queryClient.getQueryData(query.queryKey)).toBe(12)
    releaseOlder?.()
    await new Promise<void>((resolve) => setTimeout(resolve, 20))

    expect(queryClient.getQueryData(query.queryKey)).toBe(12)
    expect(calls).toBe(3)
    stop()
  })
})
