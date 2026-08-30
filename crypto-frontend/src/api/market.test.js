import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()

vi.mock('@/utils/request', () => ({ default: request }))
vi.mock('@/utils/devLog', () => ({ devWarn: vi.fn() }))

describe('market API cache namespaces', () => {
  beforeEach(() => {
    request.mockReset()
  })

  it('does not reuse raw market data for the market list endpoint', async () => {
    request.mockResolvedValueOnce({ source: 'raw' }).mockResolvedValueOnce({ source: 'list' })
    const { getMarketData, getMarketList } = await import('./market')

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
})
