import { afterEach, describe, expect, it, vi } from 'vitest'
import { shallowMount, flushPromises } from '@vue/test-utils'
import request from '@/utils/request'
import * as api from './monitor'
import DqWorkspace from '@/features/dq/DqQuarantineWorkbenchWorkspace.vue'

vi.mock('@/api/analysis', () => ({
  getDqQuarantine: vi.fn().mockResolvedValue({ data: {} }),
  getDqAutonomyStatus: vi.fn().mockResolvedValue({ data: {} }),
  acknowledgeDqIncident: vi.fn(),
  applyManualDqOverride: vi.fn(),
  releaseManualDqOverride: vi.fn()
}))
vi.mock('@/utils/websocket', () => ({
  getConnectionStatus: () => false,
  onWebSocketEvent: vi.fn(),
  offWebSocketEvent: vi.fn()
}))

const originalAdapter = request.defaults.adapter
let lastConfig
afterEach(() => {
  request.defaults.adapter = originalAdapter
})
const respond = (body) => {
  request.defaults.adapter = async (config) => {
    lastConfig = config
    return {
      config,
      status: 200,
      statusText: 'OK',
      headers: {},
      data: JSON.stringify(body)
    }
  }
}

describe('monitor real interceptor and consumer boundary', () => {
  it.each([-1, 0, 1.5, 'invalid', 999999])('normalizes invalid trend limit %j', async (limit) => {
    respond({ code: 200, data: [] })
    await api.getDqTrend(limit)
    expect(lastConfig.params).toEqual({ limit: limit === 999999 ? 1200 : 60 })
  })
  it.each([
    [
      [
        { minSigma: -1, recentHours: 0, limit: 1 },
        { minSigma: 0, recentHours: 1, limit: 10 }
      ]
    ],
    [
      [
        { minSigma: 101, recentHours: 999, limit: 9999 },
        { minSigma: 100, recentHours: 168, limit: 500 }
      ]
    ],
    [
      [
        { minSigma: 'bad', recentHours: 'bad', limit: 'bad' },
        { minSigma: 0, recentHours: 24, limit: 120 }
      ]
    ]
  ])('normalizes DQ suspect query bounds', async ([input, expected]) => {
    respond({ code: 200, data: { summary: {}, bySource: [], items: [] } })
    await api.getDqSuspectEvents(input)
    expect(lastConfig.params).toMatchObject(expected)
  })
  it.each([
    'getDataFlowOverview',
    'getKafkaStats',
    'getFlinkJobs',
    'getClickHouseStats',
    'getRedisStats',
    'getThroughputHistory'
  ])('%s preserves the bare map returned by DataFlowMonitorController', async (name) => {
    const payload = { status: 'RUNNING' }
    respond(payload)
    expect(await api[name]()).toEqual(payload)
  })
  it.each(['getLatency', 'getDq', 'getSourceHealth', 'getReleaseGate', 'getDqSuspectEvents'])(
    '%s unwraps MonitorController envelopes exactly once',
    async (name) => {
      const payload = { status: 'PASS', summary: {}, bySource: [], items: [] }
      respond({ code: 200, data: payload })
      expect(await api[name]()).toEqual(payload)
    }
  )
  it.each(['getDqTrend', 'getSourceTrend'])(
    '%s accepts empty arrays but rejects malformed trends',
    async (name) => {
      respond({ code: 200, data: [] })
      expect(await api[name]()).toEqual([])
      respond({ code: 200, data: {} })
      await expect(api[name]()).rejects.toThrow('无效结构')
    }
  )
  it.each([401, 403, 204])('does not present controlled code %s as healthy data', async (code) => {
    respond({ code, data: null })
    await expect(api.getSourceHealth()).rejects.toMatchObject({ status: code })
  })
  it.each([null, [], 'invalid'])('rejects invalid object payload %j', async (data) => {
    respond({ code: 200, data })
    await expect(api.getDqSuspectEvents()).rejects.toThrow('无效结构')
  })
  it('shows real suspect evidence through adapter → interceptor → API → workspace', async () => {
    respond({
      code: 200,
      data: {
        summary: { total_events: 3, max_deviation_sigma: 4.2 },
        bySource: [{ suspect_source: 'Binance', event_count: 3, max_deviation_sigma: 4.2 }],
        items: [{ event_id: 'e1', source: 'Binance', deviation_sigma: 4.2 }]
      }
    })
    const passthrough = {
      template: '<div><slot name="header"/><slot name="meta"/><slot name="actions"/><slot/></div>'
    }
    const stubs = Object.fromEntries(
      [
        'PageShell',
        'el-row',
        'el-col',
        'el-card',
        'el-form',
        'el-form-item',
        'el-button',
        'el-tag'
      ].map((name) => [name, passthrough])
    )
    const wrapper = shallowMount(DqWorkspace, {
      global: { stubs, directives: { loading: () => {} } }
    })
    try {
      await flushPromises()
      expect(wrapper.text()).toContain('Binance')
      expect(wrapper.text()).toContain('4.20σ')
    } finally {
      wrapper.unmount()
    }
  })
})
