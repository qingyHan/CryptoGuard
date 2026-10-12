import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import { registerAccount } from './auth'
import { getPaperTradingPerformance, getPaperTradingTrades } from './paperTrading'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))
const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})
const endpoints = [
  [
    'registration',
    () => registerAccount({ username: 'local-test', password: 'test-only' }),
    { userId: 9, username: 'local-test' }
  ],
  ['paper performance', () => getPaperTradingPerformance(1), { totalReturn: 0 }],
  ['paper trades', () => getPaperTradingTrades(1), []]
]
function respond(body) {
  request.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify(body)
  })
}
describe('remaining envelope consumers', () => {
  for (const code of [401, 403, 204]) {
    it.each(endpoints)(`rejects business ${code} from %s`, async (_name, call, data) => {
      respond({ code, data })
      await expect(call()).rejects.toMatchObject({ status: code })
    })
  }
  it.each(endpoints)('preserves successful %s data', async (_name, call, data) => {
    respond({ code: 200, data })
    await expect(call()).resolves.toEqual(data)
  })
  it('rejects a malformed successful registration profile', async () => {
    respond({ code: 200, data: {} })
    await expect(
      registerAccount({ username: 'local-test', password: 'test-only' })
    ).rejects.toThrow('用户信息响应格式无效')
  })
})
