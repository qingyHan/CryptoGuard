import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'

import { fetchFusedQuote, fetchWatchlist } from '@/domains/market/api/market-api'
import { ApiError, createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'

function client() {
  return createHttpClient({ session: createSession({ refresh: async () => null, channel: null, locks: null }) })
}

const signal = (): AbortSignal => new AbortController().signal

describe('fused price through the response envelope', () => {
  it('reads an explicit no-price withdrawal as a successful state response', async () => {
    server.use(
      http.get('/api/market/price', () =>
        HttpResponse.json({
          code: 200,
          data: {
            symbol: 'BTC-USDT',
            availability: 'UNAVAILABLE',
            generatedAt: 123,
          },
        }),
      ),
    )
    const quote = await fetchFusedQuote(client(), 'BTC-USDT', signal())
    expect(quote).toMatchObject({ availability: 'UNAVAILABLE', generatedAt: 123, price: undefined })
  })
  it('unwraps the envelope and keeps when each source last observed its price [A-W7-20]', async () => {
    server.use(http.get('/api/market/price', () => respondWith('market/price.btc')))

    const quote = await fetchFusedQuote(client(), 'BTC-USDT', signal())

    expect(quote.price).toBe(67412.5)
    expect(quote.sources.map((source) => [source.name, source.observedAt])).toEqual([
      ['binance', 1_760_753_099_200],
      ['okx', 1_760_753_099_100],
    ])
  })
})

describe('the followed pairs: refused answers', () => {
  it.each([
    ['business code 401', { code: 401, message: '认证失败，请重新登录' }, 'unauthorized', 401],
    ['business code 403', { code: 403, message: '权限不足' }, 'forbidden', 403],
    ['business code 204', { code: 204, message: 'No Content' }, 'contract', undefined],
    ['business code 500', { code: 500, message: '服务内部错误' }, 'server', 500],
  ])('rejects %s, saying how it failed [A-T7-17]', async (_label, body, kind, code) => {
    server.use(http.get('/api/user/symbols', () => HttpResponse.json(body)))

    const error: unknown = await fetchWatchlist(client(), signal()).catch((thrown: unknown) => thrown)

    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({ kind, endpoint: 'GET /user/symbols', ...(code === undefined ? {} : { code }) })
  })
})
