import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/utils/request', () => ({ default: request }))

describe('storage admin API', () => {
  it.each([
    'getStorageOverview',
    'getStorageUsageTrend',
    'getLifecyclePolicies',
    'updateLifecyclePolicy',
    'runLifecycleJob',
    'getLifecycleJob'
  ])('preserves failure codes before parsing %s data', async (method) => {
    const api = await import('./storageAdmin')
    for (const code of [401, 403, 500]) {
      request.mockResolvedValue({
        code,
        data:
          method === 'getStorageUsageTrend' || method === 'getLifecyclePolicies'
            ? []
            : { id: 3, status: 'SUCCESS' }
      })
      await expect(api[method](3, {})).rejects.toMatchObject({ status: code })
    }
  })
  beforeEach(() => request.mockReset())

  it('unwraps the storage overview payload', async () => {
    request.mockResolvedValue({ data: { usedBytes: 10 } })
    const { getStorageOverview } = await import('./storageAdmin')
    await expect(getStorageOverview()).resolves.toEqual({ usedBytes: 10 })
    expect(request).toHaveBeenCalledWith({ url: '/admin/storage/overview', method: 'get' })
  })

  it('forwards trend days and unwraps the result', async () => {
    request.mockResolvedValue({ data: [{ date: '2026-09-09', usedBytes: 10 }] })
    const { getStorageUsageTrend } = await import('./storageAdmin')
    await expect(getStorageUsageTrend(14)).resolves.toEqual([{ date: '2026-09-09', usedBytes: 10 }])
    expect(request).toHaveBeenCalledWith({
      url: '/admin/storage/usage/trend',
      method: 'get',
      params: { days: 14 }
    })
  })

  it('sends lifecycle policy updates to the selected policy', async () => {
    request.mockResolvedValue({ data: { id: 3, retentionDays: 30 } })
    const { updateLifecyclePolicy } = await import('./storageAdmin')
    await expect(updateLifecyclePolicy(3, { retentionDays: 30 })).resolves.toEqual({
      id: 3,
      retentionDays: 30
    })
    expect(request).toHaveBeenCalledWith({
      url: '/admin/lifecycle/policies/3',
      method: 'put',
      data: { retentionDays: 30 }
    })
  })
})
