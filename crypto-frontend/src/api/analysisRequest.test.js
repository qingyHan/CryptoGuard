import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))

describe('analysis API request contracts', () => {
  beforeEach(() => request.mockReset())

  it('preserves default analysis windows and serializes symbol arrays', async () => {
    request.mockResolvedValue({ items: [] })
    const api = await import('./analysis')
    await api.getTrendAnalysis('BTC-USDT')
    await api.detectAnomalies('BTC-USDT')
    await api.getCorrelationAnalysis(['BTC-USDT', 'ETH-USDT'])
    await api.batchGetMarketOverview(['BTC-USDT', 'ETH-USDT'])
    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/analysis/trend/BTC-USDT',
      method: 'get',
      params: { period: 60 }
    })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/analysis/anomaly/BTC-USDT',
      method: 'get',
      params: { window: 30 }
    })
    expect(request).toHaveBeenNthCalledWith(3, {
      url: '/analysis/correlation',
      method: 'get',
      params: { symbols: 'BTC-USDT,ETH-USDT', hours: 24 }
    })
    expect(request).toHaveBeenNthCalledWith(4, {
      url: '/analysis/overview',
      method: 'get',
      params: { symbols: 'BTC-USDT,ETH-USDT' }
    })
  })

  it('keeps model governance writes separate from read endpoints', async () => {
    request.mockResolvedValue({ items: [] })
    const api = await import('./analysis')
    const payload = { role: 'CHALLENGER', modelName: 'signal', modelVersion: 'v2', reason: 'test' }
    await api.getModelSignals('BTC-USDT')
    await api.getModelGovernance('BTC-USDT')
    await api.approveModelArtifact(payload)
    await api.promoteModelArtifact(payload)
    await api.rollbackModelArtifact(payload)
    expect(request).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({
        url: '/analysis/model/signals',
        method: 'get',
        params: expect.objectContaining({ limit: 120, timeframe: '1m' })
      })
    )
    expect(request).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ url: '/analysis/model/governance', method: 'get' })
    )
    expect(request).toHaveBeenNthCalledWith(3, {
      url: '/analysis/model/registry/approve',
      method: 'post',
      data: payload
    })
    expect(request).toHaveBeenNthCalledWith(4, {
      url: '/analysis/model/registry/promote',
      method: 'post',
      data: payload
    })
    expect(request).toHaveBeenNthCalledWith(5, {
      url: '/analysis/model/registry/rollback',
      method: 'post',
      data: payload
    })
  })
})
