import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))

describe('user symbol preference API contracts', () => {
  beforeEach(() => request.mockReset())

  it.each([401, 403, 204, 500])(
    'rejects business code %s even when data has a valid shape',
    async (code) => {
      const api = await import('./userPreference')
      const calls = [
        () => api.getUserSymbolPreferences(),
        () => api.updateUserSymbolPreferences(['BTC-USDT']),
        () => api.addCustomUserSymbolPreference('BTC-USDT', 'USDT'),
        () => api.getUserSupportedQuoteCurrencies()
      ]
      for (const [index, invoke] of calls.entries()) {
        request.mockResolvedValueOnce({
          code,
          data: index === 3 ? [{ quoteCurrency: 'USDT' }] : { selectedSymbols: ['BTC-USDT'] }
        })
        await expect(invoke()).rejects.toMatchObject({ status: code })
      }
    }
  )

  it.each(['bare', 'envelope'])(
    'preserves valid %s responses and legitimate empty collections',
    async (mode) => {
      const api = await import('./userPreference')
      const preferences = { selectedSymbols: [], maxSelectable: 20, availableSymbols: [] }
      const wrap = (data) => (mode === 'bare' ? data : { code: 200, data })
      request.mockResolvedValueOnce(wrap(preferences)).mockResolvedValueOnce(wrap([]))
      await expect(api.getUserSymbolPreferences()).resolves.toEqual(preferences)
      await expect(api.getUserSupportedQuoteCurrencies()).resolves.toEqual([])
    }
  )

  it('unwraps preference reads and writes the selected symbol list', async () => {
    request
      .mockResolvedValueOnce({ data: { selectedSymbols: ['BTC-USDT'] } })
      .mockResolvedValueOnce({ data: { selectedSymbols: ['ETH-USDT'] } })
    const api = await import('./userPreference')
    expect(await api.getUserSymbolPreferences()).toEqual({ selectedSymbols: ['BTC-USDT'] })
    expect(await api.updateUserSymbolPreferences(['ETH-USDT'])).toEqual({
      selectedSymbols: ['ETH-USDT']
    })
    expect(request).toHaveBeenNthCalledWith(1, { url: '/user/symbols', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/user/symbols',
      method: 'put',
      data: { symbols: ['ETH-USDT'] }
    })
  })

  it('uses the custom symbol endpoint and returns quote currencies', async () => {
    request
      .mockResolvedValueOnce({ data: { selectedSymbols: ['BTC-USDT'] } })
      .mockResolvedValueOnce({ data: [{ quoteCurrency: 'USDT' }] })
    const api = await import('./userPreference')
    await api.addCustomUserSymbolPreference('BTC-USDT', 'USDT')
    await api.getUserSupportedQuoteCurrencies()
    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/user/preferences/symbols/custom',
      method: 'post',
      data: { symbol: 'BTC-USDT', quoteCurrency: 'USDT' }
    })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/user/preferences/symbols/quote-currencies',
      method: 'get'
    })
  })

  it('rejects a malformed preference payload', async () => {
    const response = { data: { selectedSymbols: 'BTC-USDT' } }
    request.mockResolvedValueOnce(response)
    const api = await import('./userPreference')
    await expect(api.getUserSymbolPreferences()).rejects.toThrow('用户交易对偏好响应格式无效')
  })

  it('rejects malformed preference writes before making a request', async () => {
    const api = await import('./userPreference')
    expect(() => api.updateUserSymbolPreferences([''])).toThrow('用户交易对偏好请求格式无效')
    expect(() => api.addCustomUserSymbolPreference('', 'USDT')).toThrow('自定义交易对请求格式无效')
    expect(request).not.toHaveBeenCalled()
  })

  it('rejects an incomplete custom-symbol preference response', async () => {
    request.mockResolvedValue({ data: { symbol: 'BTC-USDT' } })
    const api = await import('./userPreference')
    await expect(api.addCustomUserSymbolPreference('BTC-USDT', 'USDT')).rejects.toThrow(
      '用户交易对偏好响应格式无效'
    )
  })

  it('rejects a malformed quote-currency payload', async () => {
    request.mockResolvedValueOnce({ data: { quoteCurrency: 'USDT' } })
    const api = await import('./userPreference')
    await expect(api.getUserSupportedQuoteCurrencies()).rejects.toThrow('计价货币响应格式无效')
  })
})
