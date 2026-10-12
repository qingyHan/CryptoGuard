import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/utils/request', () => ({ default: request }))

describe('analysis API', () => {
  beforeEach(() => request.mockReset())

  it('builds the trend request with the selected period', async () => {
    request.mockResolvedValue({})
    const { getTrendAnalysis } = await import('./analysis')
    await getTrendAnalysis('BTC-USDT', 120)
    expect(request).toHaveBeenCalledWith({
      url: '/analysis/trend/BTC-USDT',
      method: 'get',
      params: { period: 120 }
    })
  })

  it('serializes correlation symbols and window exactly once', async () => {
    request.mockResolvedValue({})
    const { getCorrelationAnalysis } = await import('./analysis')
    await getCorrelationAnalysis(['BTC-USDT', 'ETH-USDT'], 48)
    expect(request).toHaveBeenCalledWith({
      url: '/analysis/correlation',
      method: 'get',
      params: { symbols: 'BTC-USDT,ETH-USDT', hours: 48 }
    })
  })

  it('requests indicators without leaking query parameters', async () => {
    request.mockResolvedValue({})
    const { getTechnicalIndicators } = await import('./analysis')
    await getTechnicalIndicators('ETH-USDT')
    expect(request).toHaveBeenCalledWith({ url: '/analysis/indicators/ETH-USDT', method: 'get' })
  })
})
