import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))

describe('strategy API request contracts', () => {
  beforeEach(() => request.mockReset())

  it('keeps CRUD endpoints and update payloads explicit', async () => {
    request
      .mockResolvedValueOnce({ data: [] })
      .mockResolvedValue({ data: { id: 7, parameters: {} } })
    const api = await import('./strategy')
    const data = {
      strategyName: 'Spike',
      strategyType: 'PRICE_SPIKE',
      symbols: 'BTC-USDT',
      parameters: { threshold: 2 },
      enabled: true
    }
    await api.getStrategies({ enabled: true })
    await api.getStrategyDetail(7)
    await api.createStrategy(data)
    await api.updateStrategy(7, data)
    await api.deleteStrategy(7)

    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/strategies',
      method: 'get',
      params: { enabled: true }
    })
    expect(request).toHaveBeenNthCalledWith(2, { url: '/strategies/7', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(3, { url: '/strategies', method: 'post', data })
    expect(request).toHaveBeenNthCalledWith(4, { url: '/strategies/7', method: 'put', data })
    expect(request).toHaveBeenNthCalledWith(5, { url: '/strategies/7', method: 'delete' })
  })

  it('sends enablement as a query parameter and exposes validation/statistics endpoints', async () => {
    request.mockResolvedValue({})
    const api = await import('./strategy')
    await api.toggleStrategy('s-1', false)
    await api.validateStrategy({ strategyType: 'RSI' })
    await api.getStrategyStatistics()

    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/strategies/s-1/toggle',
      method: 'put',
      params: { enabled: false }
    })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/strategies/validate',
      method: 'post',
      data: { strategyType: 'RSI' }
    })
    expect(request).toHaveBeenNthCalledWith(3, { url: '/strategies/statistics', method: 'get' })
  })
})
