import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import * as api from './userPreference'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))

const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})

const endpoints = [
  ['getUserSymbolPreferences', [], { selectedSymbols: ['BTC-USDT'] }],
  ['updateUserSymbolPreferences', [['BTC-USDT']], { selectedSymbols: ['BTC-USDT'] }],
  [
    'addCustomUserSymbolPreference',
    ['BTC-USDT', 'USDT'],
    { selectedSymbols: ['BTC-USDT'], addedSymbol: 'BTC-USDT' }
  ],
  ['getUserSupportedQuoteCurrencies', [], [{ quoteCurrency: 'USDT', symbolCount: 1 }]]
]

function respondWith(body) {
  request.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify(body)
  })
}

describe('user preference boundary through the actual response interceptor', () => {
  for (const code of [401, 403, 204]) {
    it.each(endpoints)(`rejects preserved business ${code} from %s`, async (method, args, data) => {
      respondWith({ code, data })
      await expect(api[method](...args)).rejects.toMatchObject({ status: code })
    })
  }
  it.each(endpoints)('preserves successful %s response fields', async (method, args, data) => {
    respondWith({ code: 200, data })
    await expect(api[method](...args)).resolves.toEqual(data)
  })
})
