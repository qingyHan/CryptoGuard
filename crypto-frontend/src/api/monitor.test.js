import { beforeEach, describe, expect, it, vi } from 'vitest'
// [P5-A7] getDqSuspectEvents 契约测试在本文件尾部

const requestMock = vi.hoisted(() => vi.fn())
const devLog = vi.hoisted(() => ({
  devWarn: vi.fn()
}))

vi.mock('@/utils/request', () => ({
  default: requestMock
}))

vi.mock('@/utils/devLog', () => devLog)

describe('monitor api', () => {
  beforeEach(() => {
    requestMock.mockReset()
    devLog.devWarn.mockReset()
  })

  it('returns data flow overview when monitor API returns an object payload', async () => {
    const { getDataFlowOverview } = await import('./monitor')
    const overview = {
      kafka: { status: 'UP' },
      flink: { runningJobs: 7 }
    }
    requestMock.mockResolvedValue(overview)

    await expect(getDataFlowOverview()).resolves.toBe(overview)
    expect(requestMock).toHaveBeenCalledWith({
      url: '/monitor/overview',
      method: 'get',
      timeout: 10000
    })
  })

  it('routes invalid monitor overview diagnostics through devWarn and rethrows', async () => {
    const { getDataFlowOverview } = await import('./monitor')
    requestMock.mockResolvedValue(null)

    await expect(getDataFlowOverview()).rejects.toThrow('监控概览接口返回空数据')
    expect(devLog.devWarn).toHaveBeenCalledWith(
      'Failed to get data flow overview:',
      expect.any(Error)
    )
  })

  it('routes request failures through devWarn and rethrows the original error', async () => {
    const { getDataFlowOverview } = await import('./monitor')
    const error = new Error('monitor unavailable')
    requestMock.mockRejectedValue(error)

    await expect(getDataFlowOverview()).rejects.toBe(error)
    expect(devLog.devWarn).toHaveBeenCalledWith('Failed to get data flow overview:', error)
  })

  it('requests release gate readiness for DQ incident visibility', async () => {
    const { getReleaseGate } = await import('./monitor')
    const snapshot = {
      status: 'FAIL',
      dqQuarantine: {
        incidentStatus: 'UNKNOWN',
        incidentReason: 'primaryEvidence=unavailable,error=clickhouse unavailable'
      }
    }
    requestMock.mockResolvedValue(snapshot)

    await expect(getReleaseGate()).resolves.toBe(snapshot)
    expect(requestMock).toHaveBeenCalledWith({
      url: '/monitor/release-gate',
      method: 'get'
    })
  })

  it('[P5-A7] getDqSuspectEvents passes filters straight through to /monitor/dq/suspect', async () => {
    const { getDqSuspectEvents } = await import('./monitor')
    const payload = { data: { summary: {}, bySource: [], items: [] } }
    requestMock.mockResolvedValue(payload)

    const params = {
      symbol: 'BTC-USDT',
      source: 'Binance',
      minSigma: 3,
      recentHours: 24,
      limit: 120
    }
    await expect(getDqSuspectEvents(params)).resolves.toBe(payload)
    expect(requestMock).toHaveBeenCalledWith({
      url: '/monitor/dq/suspect',
      method: 'get',
      params
    })
  })
})
