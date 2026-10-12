import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import * as api from './storageAdmin'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))
const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})
const endpoints = [
  ['getStorageOverview', [], { mysqlBytes: 1024 }],
  ['getStorageUsageTrend', [7], []],
  ['getLifecyclePolicies', [], []],
  ['updateLifecyclePolicy', [3, { ttlDays: 30 }], { id: 3, ttlDays: 30 }],
  ['runLifecycleJob', [{ dryRun: true }], { status: 'SUCCESS' }],
  ['getLifecycleJob', ['job-1'], { jobId: 'job-1' }]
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
describe('storage API through the real response interceptor', () => {
  for (const code of [401, 403]) {
    it.each(endpoints)(
      `rejects ${code} with a plausible payload from %s`,
      async (method, args, data) => {
        respond({ code, data })
        await expect(api[method](...args)).rejects.toMatchObject({ status: code })
      }
    )
  }
  it.each(endpoints)('retains the successful %s payload', async (method, args, data) => {
    respond({ code: 200, data })
    await expect(api[method](...args)).resolves.toEqual(data)
  })
})
