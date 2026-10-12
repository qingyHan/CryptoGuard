import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import {
  createBacktestRun,
  getBacktestRun,
  getBacktestRunEquity,
  getBacktestRunTrades,
  runBacktest
} from './backtest'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))
const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})
const runId = 'a'.repeat(32)
const params = { symbol: 'BTC-USDT', startTime: 1000, endTime: 2000 }
const endpoints = [
  ['create', () => createBacktestRun(params), { runId }],
  ['detail', () => getBacktestRun(runId), { totalReturn: 2 }],
  ['equity', () => getBacktestRunEquity(runId), [{ timestamp: 1000, equity: 100 }]],
  ['trades', () => getBacktestRunTrades(runId), [{ type: 'BUY', price: 100 }]]
]
function respond(body) {
  const adapter = vi.fn(async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify(body)
  }))
  request.defaults.adapter = adapter
  return adapter
}
describe('backtest response envelopes through the real transport', () => {
  for (const code of [401, 403, 204]) {
    it.each(endpoints)(
      `rejects business ${code} with otherwise valid %s data`,
      async (_name, call, data) => {
        respond({ code, data })
        await expect(call()).rejects.toMatchObject({ status: code })
      }
    )
    it(`does not fetch details after a business ${code} creation failure`, async () => {
      const adapter = respond({ code, data: { runId } })
      await expect(runBacktest(params)).rejects.toMatchObject({ status: code })
      expect(adapter).toHaveBeenCalledOnce()
    })
  }
  it.each(endpoints)('preserves successful %s data', async (_name, call, data) => {
    respond({ code: 200, data })
    await expect(call()).resolves.toEqual(data)
  })
})
