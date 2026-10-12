import { beforeEach, describe, expect, it, vi } from 'vitest'

const { request } = vi.hoisted(() => ({ request: vi.fn() }))

vi.mock('@/utils/request', () => ({ default: request }))
vi.mock('@/utils/devLog', () => ({ devWarn: vi.fn() }))

import {
  getFundingRateHistory,
  getKlineData,
  getMarketData,
  getMarketList,
  getMarketKline,
  getMarketPrice
} from './market'

describe('market API cache namespaces', () => {
  it('accepts the Java NON_NULL empty funding response without inventing a sample', async () => {
    request.mockResolvedValueOnce({
      code: 200,
      data: { symbol: 'BTC-USDT', history: [], count: 0, provenance: 'NO_SAMPLE' }
    })
    expect(await getFundingRateHistory('BTC-USDT')).toEqual({
      symbol: 'BTC-USDT',
      latest: null,
      history: [],
      count: 0,
      provenance: 'NO_SAMPLE'
    })
  })
  it.each([
    { history: [], count: 1, provenance: 'NO_SAMPLE' },
    { history: [{}], count: 1, provenance: 'OBSERVED' },
    { history: [{}], latest: {}, count: 1, provenance: 'NO_SAMPLE' }
  ])('rejects contradictory funding facts %j', async (data) => {
    request.mockResolvedValueOnce({ code: 200, data: { symbol: 'BTC-USDT', ...data } })
    await expect(getFundingRateHistory('BTC-USDT')).rejects.toThrow('资金费率响应格式无效')
  })
  it('reads the Java historical K-line response envelope', async () => {
    const rows = [
      { openTime: '2026-09-18 10:00:00', open: 1, close: 2, low: 1, high: 2, volume: 3 }
    ]
    request.mockResolvedValueOnce({
      code: 200,
      data: { symbol: 'ETH-USDT', interval: '1m', data: rows, count: 1 }
    })
    expect(
      await getKlineData('ETH-USDT', '1m', { startTime: '2026-09-18T09:00:00Z' })
    ).toMatchObject({ data: rows, status: 'OK', count: 1 })
  })
  it('keeps feedback options outside market query parameters', async () => {
    request.mockResolvedValueOnce({
      code: 200,
      data: { symbol: 'BTC-USDT', history: [], count: 0, provenance: 'NO_SAMPLE' }
    })
    await getFundingRateHistory('BTC-USDT', { hours: 24 }, { errorFeedback: 'inline' })
    expect(request).toHaveBeenLastCalledWith(
      expect.objectContaining({
        errorFeedback: 'inline',
        params: { hours: 24, limit: 720 }
      })
    )
    request.mockResolvedValueOnce({ data: [] })
    await getMarketList({ scope: 'test' }, { errorFeedback: 'inline' })
    expect(request).toHaveBeenLastCalledWith(
      expect.objectContaining({ errorFeedback: 'inline', params: { scope: 'test' } })
    )
    request.mockResolvedValueOnce({ code: 200, data: { data: [], count: 0 } })
    await getMarketKline('BTC-USDT', '1m', 'fused', 100, { errorFeedback: 'inline' })
    expect(request).toHaveBeenLastCalledWith(
      expect.objectContaining({
        errorFeedback: 'inline',
        params: { symbol: 'BTC-USDT', interval: '1m', source: 'fused', limit: 100 }
      })
    )
    request.mockResolvedValueOnce({ code: 200, data: { price: 100 } })
    await getMarketPrice('BTC-USDT', 'fused', ['okx'], { errorFeedback: 'inline' })
    expect(request).toHaveBeenLastCalledWith(
      expect.objectContaining({
        errorFeedback: 'inline',
        params: { symbol: 'BTC-USDT', source: 'fused', sources: 'okx' }
      })
    )
  })
  beforeEach(() => {
    request.mockReset()
  })

  it.each([
    [{ code: 200, data: [{ symbol: 'BTC-USDT', price: 1 }] }],
    [[{ symbol: 'BTC-USDT', price: 1 }]]
  ])('normalizes the market list response to rows: %j', async (response) => {
    request.mockResolvedValueOnce(response)
    await expect(getMarketList()).resolves.toEqual([{ symbol: 'BTC-USDT', price: 1 }])
  })

  it('rejects a malformed market list instead of returning an object shell', async () => {
    request.mockResolvedValueOnce({ code: 200, data: { unexpected: true } })
    await expect(getMarketList()).rejects.toThrow('市场数据响应格式无效')
  })

  it.each([401, 403, 204])(
    'rejects business %i even when a market array is present',
    async (code) => {
      request.mockResolvedValueOnce({ code, data: [{ symbol: 'BTC-USDT', price: 1 }] })
      await expect(getMarketList()).rejects.toMatchObject({ status: code })
    }
  )

  it('does not reuse raw market data for the market list endpoint', async () => {
    request
      .mockResolvedValueOnce({ source: 'raw' })
      .mockResolvedValueOnce({ data: [{ source: 'list' }] })

    await getMarketData({ scope: 'same' })
    await getMarketList({ scope: 'same' })

    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/market/data',
      method: 'get',
      params: { scope: 'same' }
    })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/market/list',
      method: 'get',
      params: { scope: 'same' }
    })
  })

  it.each([[[]], [{ data: [] }], [{ code: 200, data: [] }]])(
    'exposes empty K-line responses without reporting a failure: %j',
    async (response) => {
      request.mockResolvedValueOnce(response)
      const result = await getKlineData('BTC-USDT', '1m')
      expect(result).toMatchObject({
        data: [],
        count: 0,
        status: 'EMPTY',
        dataState: { state: 'empty', source: 'api', updatedAt: null }
      })
    }
  )

  it('preserves successful K-line rows and the existing response contract', async () => {
    const rows = [{ timestamp: 1000, close: 100 }]
    request.mockResolvedValueOnce({ data: rows, count: 1 })
    const result = await getKlineData('BTC/USDT', '1m')
    expect(result).toMatchObject({
      data: rows,
      count: 1,
      status: 'OK',
      dataState: { state: 'success', data: rows }
    })
    expect(request).toHaveBeenCalledWith(
      expect.objectContaining({ url: '/market/kline/BTC%2FUSDT' })
    )
  })

  it('marks a failed K-line request unavailable rather than empty', async () => {
    request.mockRejectedValueOnce(new Error('offline'))
    expect(await getKlineData('BTC-USDT', '1m')).toMatchObject({
      status: 'UNAVAILABLE',
      dataState: { state: 'error', errorCode: 'market_data_unavailable', retryable: true }
    })
  })

  it.each([401, 403])('maps HTTP %i to non-retryable permission state', async (status) => {
    request.mockRejectedValueOnce({ response: { status } })
    expect(await getKlineData('BTC-USDT', '1m')).toMatchObject({
      status: 'UNAVAILABLE',
      dataState: { state: 'permission-denied', data: null, retryable: false }
    })
  })

  it.each([null, {}, { data: 'invalid' }])(
    'does not turn malformed response %j into an empty dataset',
    async (response) => {
      request.mockResolvedValueOnce(response)
      expect(await getKlineData('BTC-USDT', '1m')).toMatchObject({
        status: 'UNAVAILABLE',
        dataState: { state: 'error', errorCode: 'invalid_market_response', retryable: false }
      })
    }
  )
})
