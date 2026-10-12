import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/utils/request', () => ({ default: request }))

describe('arbitrage API', () => {
  beforeEach(() => request.mockReset())
  it('forwards the opportunity query without reshaping it', async () => {
    request.mockResolvedValue({ data: { items: [], topSymbols: [], topRoutes: [] } })
    const { getArbitrageOpportunities } = await import('./arbitrage')
    await getArbitrageOpportunities({ symbol: 'BTC-USDT', recentHours: 24, limit: 120 })
    expect(request).toHaveBeenCalledWith({
      url: '/arbitrage/opportunities',
      method: 'get',
      params: { symbol: 'BTC-USDT', recentHours: 24, limit: 120 }
    })
  })
})
