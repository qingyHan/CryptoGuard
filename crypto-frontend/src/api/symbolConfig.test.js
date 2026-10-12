import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))

describe('symbol config API request contracts', () => {
  beforeEach(() => request.mockReset())

  it('uses the configuration CRUD and collection endpoints', async () => {
    request
      .mockResolvedValueOnce({ data: [] })
      .mockResolvedValueOnce({ data: { records: [], total: 0 } })
      .mockResolvedValue({ data: { id: 3, symbol: 'BTC-USDT' } })
    const api = await import('./symbolConfig')
    const data = { symbol: 'BTC-USDT', isActive: true }
    await api.getActiveSymbols()
    await api.querySymbolConfigs({ current: 1, size: 20 })
    await api.getSymbolConfigById(3)
    await api.addSymbolConfig(data)
    await api.updateSymbolConfig(3, data)
    await api.deleteSymbolConfig(3)
    await api.toggleSymbolStatus(3, false)
    await api.batchDeleteSymbols([3, 4])
    request.mockResolvedValueOnce({ data: [] })
    await api.getCollectableSymbols()

    expect(request).toHaveBeenNthCalledWith(1, { url: '/symbol-config/active', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/symbol-config/page',
      method: 'get',
      params: { current: 1, size: 20 }
    })
    expect(request).toHaveBeenNthCalledWith(3, { url: '/symbol-config/3', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(4, { url: '/symbol-config', method: 'post', data })
    expect(request).toHaveBeenNthCalledWith(5, { url: '/symbol-config/3', method: 'put', data })
    expect(request).toHaveBeenNthCalledWith(6, { url: '/symbol-config/3', method: 'delete' })
    expect(request).toHaveBeenNthCalledWith(7, {
      url: '/symbol-config/3/toggle',
      method: 'patch',
      params: { isActive: false }
    })
    expect(request).toHaveBeenNthCalledWith(8, {
      url: '/symbol-config/batch',
      method: 'delete',
      data: [3, 4]
    })
    expect(request).toHaveBeenNthCalledWith(9, { url: '/symbol-config/collectable', method: 'get' })
  })

  it('normalizes candidate defaults and encodes candidate symbols', async () => {
    request.mockResolvedValue({ data: [] })
    const api = await import('./symbolConfig')
    await api.getSymbolCandidates()
    await api.getSymbolCandidates(false)
    await api.getSupportedQuoteCurrencies()
    await api.updateCandidateSymbolStatus('BTC/USDT', true)
    expect(request).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({
        params: { onlyMissing: true, minExchangeCount: 1, enabledOnly: true }
      })
    )
    expect(request).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({
        params: { onlyMissing: false, minExchangeCount: 1, enabledOnly: true }
      })
    )
    expect(request).toHaveBeenNthCalledWith(3, {
      url: '/symbol-config/quote-currencies',
      method: 'get',
      params: { enabledOnly: true }
    })
    expect(request).toHaveBeenNthCalledWith(4, {
      url: '/symbol-config/candidates/BTC%2FUSDT/status',
      method: 'patch',
      params: { enabled: true }
    })
  })

  it('covers validation, import and administrator catalog requests', async () => {
    request.mockResolvedValue({ data: {} })
    const api = await import('./symbolConfig')
    await api.validateSymbolCandidate('ETH-USDT', 'USDT')
    await api.batchImportSymbolCandidates(['ETH-USDT'], {
      quoteCurrency: 'USDT',
      isActive: true,
      collectEnabled: false
    })
    await api.getAdminSymbolCatalog({ exchange: 'OKX' })
    await api.validateAdminSymbol('ETH-USDT', 'USDT')
    await api.syncAdminSymbols({ dryRun: true })
    expect(request).toHaveBeenCalledTimes(5)
    expect(request).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ url: '/symbol-config/batch-import', method: 'post' })
    )
    expect(request).toHaveBeenNthCalledWith(5, {
      url: '/admin/symbols/sync',
      method: 'post',
      data: { dryRun: true }
    })
  })
})
