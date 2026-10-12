import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import * as api from './symbolConfig'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))
const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})
const endpoints = [
  ['getActiveSymbols', [], []],
  ['querySymbolConfigs', [{}], { records: [], total: 0 }],
  ['getSymbolConfigById', [3], { id: 3, symbol: 'BTC-USDT' }],
  ['addSymbolConfig', [{ symbol: 'BTC-USDT' }], 'ok', true],
  ['updateSymbolConfig', [3, {}], 'ok', true],
  ['deleteSymbolConfig', [3], 'ok', true],
  ['toggleSymbolStatus', [3, true], 'ok', true],
  ['batchDeleteSymbols', [[3]], 'ok', true],
  ['getCollectableSymbols', [], []],
  ['getSymbolCandidates', [], []],
  ['getSupportedQuoteCurrencies', [], ['USDT']],
  ['validateSymbolCandidate', ['BTC-USDT', 'USDT'], { valid: true }],
  ['batchImportSymbolCandidates', [['BTC-USDT']], { inserted: 1 }],
  ['updateCandidateSymbolStatus', ['BTC-USDT', true], 'ok', true],
  ['getAdminSymbolCatalog', [{}], []],
  ['validateAdminSymbol', ['BTC-USDT', 'USDT'], { valid: true }],
  ['syncAdminSymbols', [{}], { inserted: 1, updated: 0 }]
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
describe('symbol administration through the actual response interceptor', () => {
  it('rejects a null record after JSON decoding rather than passing it to the table', async () => {
    respond({ code: 200, data: { records: [null], total: 1 } })
    await expect(api.querySymbolConfigs({})).rejects.toThrow('分页响应格式无效')
  })
  it('normalizes numeric-string totals through the actual API path', async () => {
    respond({ code: 200, data: { records: [{ id: 1, symbol: 'BTC-USDT' }], total: '1' } })
    await expect(api.querySymbolConfigs({})).resolves.toMatchObject({ total: 1 })
  })
  it('covers every exported API method', () => {
    expect(endpoints.map(([name]) => name).sort()).toEqual(Object.keys(api).sort())
  })
  for (const code of [401, 403]) {
    it.each(endpoints)(
      `rejects business ${code} from %s even with plausible data`,
      async (method, args, data) => {
        respond({ code, data })
        await expect(api[method](...args)).rejects.toMatchObject({ status: code })
      }
    )
  }
  it.each(endpoints)(
    'preserves %s successful return shape',
    async (method, args, data, envelope) => {
      const body = { code: 200, data }
      respond(body)
      await expect(api[method](...args)).resolves.toEqual(envelope ? body : data)
    }
  )
})
