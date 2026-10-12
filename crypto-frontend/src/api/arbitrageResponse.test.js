import { afterEach, describe, expect, it } from 'vitest'
import request from '@/utils/request'
import { getArbitrageOpportunities } from './arbitrage'

const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})

function respond(body) {
  request.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify(body)
  })
}

describe('arbitrage API response boundary', () => {
  it('unwraps the validated business payload at the API boundary', async () => {
    const body = {
      code: 200,
      message: 'success',
      data: { items: [], summary: {}, topSymbols: [], topRoutes: [] }
    }
    respond(body)
    expect(await getArbitrageOpportunities({ limit: 120 })).toEqual(body.data)
  })

  it.each([null, {}, { items: [], topSymbols: [], topRoutes: {} }])(
    'rejects malformed successful payload %j',
    async (data) => {
      respond({ code: 200, data })
      await expect(getArbitrageOpportunities()).rejects.toThrow('套利响应格式无效')
    }
  )

  it('rejects unsuccessful business responses through the shared interceptor', async () => {
    respond({ code: 500, message: 'arbitrage unavailable', data: null })
    await expect(getArbitrageOpportunities()).rejects.toThrow('arbitrage unavailable')
  })
})
