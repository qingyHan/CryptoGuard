import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.hoisted(() => vi.fn())

vi.mock('@/utils/request', () => ({ default: request }))

import { querySymbolConfigs, syncAdminSymbols } from './symbolConfig'
import { getStorageOverview, getStorageUsageTrend } from './storageAdmin'

describe('管理端 API 响应归一化', () => {
  beforeEach(() => {
    request.mockReset()
  })

  it('unwraps symbol management ApiResponse payloads', async () => {
    request
      .mockResolvedValueOnce({ code: 200, data: { records: [{ id: 1 }], total: 1 } })
      .mockResolvedValueOnce({ code: 200, data: { inserted: 3, updated: 2 } })

    await expect(querySymbolConfigs({ current: 1 })).resolves.toEqual({
      records: [{ id: 1 }],
      total: 1
    })
    await expect(syncAdminSymbols({})).resolves.toEqual({ inserted: 3, updated: 2 })
  })

  it('unwraps storage governance ApiResponse payloads', async () => {
    request
      .mockResolvedValueOnce({ code: 200, data: { mysqlBytes: 1024 } })
      .mockResolvedValueOnce({ code: 200, data: [{ ts: '2026-07-30T10:00:00Z' }] })

    await expect(getStorageOverview()).resolves.toEqual({ mysqlBytes: 1024 })
    await expect(getStorageUsageTrend(7)).resolves.toEqual([{ ts: '2026-07-30T10:00:00Z' }])
  })
})
