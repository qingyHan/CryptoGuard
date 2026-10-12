import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))
const params = {
  symbol: 'BTC-USDT',
  startTime: 1781850000000,
  endTime: 1781853600000,
  initialCash: 25000,
  strategyParams: { fastPeriod: 8 }
}
const runId = 'a'.repeat(32)

describe('backtest API request contracts', () => {
  beforeEach(() => request.mockReset())

  it('uses the documented endpoints for run resources', async () => {
    request
      .mockResolvedValueOnce({ data: { runId } })
      .mockResolvedValueOnce({ data: { runId } })
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce({ accountId: 'p1' })
    const api = await import('./backtest')
    await api.createBacktestRun(params)
    await api.getBacktestRun(runId)
    await api.getBacktestRunTrades(runId)
    await api.getBacktestRunEquity(runId)
    await api.createPaperTradingAccountFromBacktest(runId)

    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/backtests/runs',
      method: 'post',
      data: params
    })
    expect(request).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ url: `/backtests/runs/${runId}`, method: 'get' })
    )
    expect(request).toHaveBeenNthCalledWith(
      3,
      expect.objectContaining({ url: `/backtests/runs/${runId}/trades`, method: 'get' })
    )
    expect(request).toHaveBeenNthCalledWith(
      4,
      expect.objectContaining({ url: `/backtests/runs/${runId}/equity`, method: 'get' })
    )
    expect(request).toHaveBeenNthCalledWith(5, {
      url: `/backtests/runs/${runId}/paper-trading-account`,
      method: 'post'
    })
  })

  it.each([
    ['runMACDBacktest', 'MACD'],
    ['runRSIBacktest', 'RSI']
  ])('adds %s without changing the caller payload', async (method, strategyType) => {
    request.mockResolvedValueOnce({ data: { runId } }).mockResolvedValueOnce({ data: { runId } })
    const api = await import('./backtest')
    const original = structuredClone(params)
    await api[method](params)
    expect(request).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ data: { ...params, strategyType } })
    )
    expect(params).toEqual(original)
  })

  it.each([{ data: { runId } }])('loads details for response %j', async (created) => {
    const detail = { runId, status: 'COMPLETED' }
    request.mockResolvedValueOnce(created).mockResolvedValueOnce({ code: 200, data: detail })
    const { runBacktest } = await import('./backtest')
    expect(await runBacktest(params)).toEqual(detail)
    expect(request).toHaveBeenNthCalledWith(2, { url: `/backtests/runs/${runId}`, method: 'get' })
  })

  it('rejects creation responses without a run ID before fetching details', async () => {
    const response = { message: 'no run' }
    request.mockResolvedValueOnce(response)
    const { runBacktest } = await import('./backtest')
    await expect(runBacktest(params)).rejects.toThrow('回测创建响应格式无效')
    expect(request).toHaveBeenCalledTimes(1)
  })

  it('propagates creation failure without fetching details', async () => {
    const failure = new Error('offline')
    request.mockRejectedValueOnce(failure)
    const { runBacktest } = await import('./backtest')
    await expect(runBacktest(params)).rejects.toBe(failure)
    expect(request).toHaveBeenCalledTimes(1)
  })

  it('requests the strategy catalog', async () => {
    request.mockResolvedValueOnce([])
    const { getAvailableStrategies } = await import('./backtest')
    await getAvailableStrategies()
    expect(request).toHaveBeenCalledWith({ url: '/backtests/strategies', method: 'get' })
  })

  it.each([null, {}, false, [null], [''], [{ description: 'missing identity' }]])(
    'rejects malformed strategy catalog %j',
    async (data) => {
      request.mockResolvedValueOnce({ code: 200, data })
      const { getAvailableStrategies } = await import('./backtest')
      await expect(getAvailableStrategies()).rejects.toThrow('策略目录响应格式无效')
    }
  )

  it('rejects a non-success strategy catalog response', async () => {
    request.mockResolvedValueOnce({ code: 403, data: [] })
    const { getAvailableStrategies } = await import('./backtest')
    await expect(getAvailableStrategies()).rejects.toMatchObject({ status: 403 })
  })
})
