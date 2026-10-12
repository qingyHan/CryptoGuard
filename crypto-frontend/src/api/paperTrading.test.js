import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))

describe('paper trading API request contracts', () => {
  beforeEach(() => request.mockReset())

  it('keeps account creation and read-only resource paths separate', async () => {
    request.mockResolvedValue({ accountId: 'a1' })
    const api = await import('./paperTrading')
    const params = {
      symbol: 'BTC-USDT',
      strategyType: 'MACD',
      interval: '1m',
      initialCash: 10000,
      feeRate: 0.001,
      slippageBps: 5,
      positionSize: 0.95
    }
    await api.startPaperTradingAccount(params)
    await api.getPaperTradingAccount('a1')
    await api.getPaperTradingPerformance('a1')
    await api.getPaperTradingTrades('a1')
    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/paper-trading/accounts',
      method: 'post',
      data: params
    })
    expect(request).toHaveBeenNthCalledWith(2, { url: '/paper-trading/accounts/a1', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(3, {
      url: '/paper-trading/accounts/a1/performance',
      method: 'get'
    })
    expect(request).toHaveBeenNthCalledWith(4, {
      url: '/paper-trading/accounts/a1/trades',
      method: 'get'
    })
  })

  it('sends manual and realtime bars to distinct write endpoints', async () => {
    request.mockResolvedValue({ accountId: 'a1' })
    const api = await import('./paperTrading')
    const bar = { open: 100, close: 101, signal: 'BUY' }
    await api.feedPaperTradingBar(7, bar)
    await api.feedPaperTradingRealtimeBar(7, { interval: '1m', signalSource: 'MODEL' })
    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/paper-trading/accounts/7/bars',
      method: 'post',
      data: bar
    })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/paper-trading/accounts/7/feed/realtime',
      method: 'post',
      data: { interval: '1m', signalSource: 'MODEL' }
    })
  })

  it('unwraps the backend ApiResponse payload for every resource operation', async () => {
    const snapshot = { accountId: 'a1' }
    request.mockResolvedValue({ code: 200, data: snapshot })
    const api = await import('./paperTrading')
    await expect(api.startPaperTradingAccount({})).resolves.toEqual(snapshot)
    await expect(api.getPaperTradingAccount('a1')).resolves.toEqual(snapshot)
    await expect(api.feedPaperTradingBar('a1', {})).resolves.toEqual(snapshot)
    await expect(api.feedPaperTradingRealtimeBar('a1', {})).resolves.toEqual(snapshot)
    await expect(api.getPaperTradingPerformance('a1')).resolves.toEqual(snapshot)
    await expect(api.getPaperTradingTrades('a1')).resolves.toEqual(snapshot)
  })

  it('rejects invalid account payloads at all account write/read boundaries', async () => {
    request.mockResolvedValue({ code: 200, data: null })
    const api = await import('./paperTrading')
    await expect(api.startPaperTradingAccount({})).rejects.toThrow('模拟盘账户响应格式无效')
    await expect(api.getPaperTradingAccount('a1')).rejects.toThrow('模拟盘账户响应格式无效')
    await expect(api.feedPaperTradingBar('a1', {})).rejects.toThrow('模拟盘账户响应格式无效')
    await expect(api.feedPaperTradingRealtimeBar('a1', {})).rejects.toThrow(
      '模拟盘账户响应格式无效'
    )
  })
})
