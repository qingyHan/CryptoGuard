import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import {
  getDqQuarantine,
  getDqAutonomyStatus,
  acknowledgeDqIncident,
  applyManualDqOverride,
  releaseManualDqOverride
} from './analysis'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))
const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})
const calls = [
  getDqQuarantine,
  getDqAutonomyStatus,
  acknowledgeDqIncident,
  applyManualDqOverride,
  releaseManualDqOverride
]
const respond = (body) => {
  request.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify(body)
  })
}
describe('DQ response boundary through the real transport', () => {
  it.each([
    { items: [null] },
    { items: ['row'] },
    { items: {} },
    { topReasons: [false] },
    { lifecycleHistory: [null] },
    { remediationHistory: [[]] },
    { manualOverrideHistory: [1] },
    { acknowledgementHistory: 'history' },
    { summary: [] },
    { incident: 'NORMAL' },
    { remediation: { active: 'false' } },
    { manualOverride: { pauseExchange: 0 } },
    { acknowledgement: { active: 'true' } }
  ])('rejects malformed quarantine fields: %j', async (data) => {
    respond({ code: 200, data })
    await expect(getDqQuarantine()).rejects.toThrow('DQ 响应格式无效')
  })
  it.each([
    { ready: 'false' },
    { collectorCompliant: 0 },
    { reasons: [null] },
    { expectedSuppressedSymbols: 'BTC-USDT' },
    { observedActiveSymbols: [{}] },
    { observedDqRemediation: { forceLoadShedding: 'false' } }
  ])('rejects malformed autonomy fields: %j', async (data) => {
    respond({ code: 200, data })
    await expect(getDqAutonomyStatus()).rejects.toThrow('DQ 响应格式无效')
  })
  for (const call of [acknowledgeDqIncident, applyManualDqOverride, releaseManualDqOverride]) {
    it(`${call.name} does not accept a string boolean as successful state`, async () => {
      respond({ code: 200, data: { active: 'false' } })
      await expect(call()).rejects.toThrow('DQ 响应格式无效')
    })
  }
  it('preserves valid false, zero, empty collections and unknown metadata', async () => {
    const data = {
      summary: { total: 0 },
      items: [{ dq_score: 0 }],
      topReasons: [],
      incident: { status: 'NORMAL' },
      remediation: { active: false, suppressedSymbols: [] },
      manualOverride: { active: false, pauseExchange: false },
      acknowledgement: { active: false },
      lifecycleHistory: [],
      remediationHistory: [],
      manualOverrideHistory: [],
      acknowledgementHistory: [],
      extension: { version: 1 }
    }
    respond({ code: 200, data })
    await expect(getDqQuarantine()).resolves.toEqual(data)
  })
  for (const call of calls) {
    it.each([401, 403, 204])(`${call.name} rejects controlled failure %s`, async (code) => {
      respond({ code, data: { active: true } })
      await expect(call()).rejects.toMatchObject({ status: code })
    })
    it.each([{ data: null }, { data: [] }, { data: 'invalid' }])(
      `${call.name} rejects malformed data $data`,
      async ({ data }) => {
        respond({ code: 200, data })
        await expect(call()).rejects.toThrow('DQ 响应格式无效')
      }
    )
    it(`${call.name} returns the successful object`, async () => {
      respond({ code: 200, data: { active: false } })
      await expect(call()).resolves.toEqual({ active: false })
    })
  }
})
