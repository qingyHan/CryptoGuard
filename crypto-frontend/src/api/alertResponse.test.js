import { afterEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import * as api from './alert'
import { parseUnreadCount } from '@/utils/unreadCountResponse'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))

const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})

function respondWith(body) {
  // Only replace network I/O: Axios JSON parsing and the real response interceptor run.
  request.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify(body)
  })
}

describe('alert API response boundary with real request interceptor', () => {
  it.each([0, 12])(
    'decodes real serialized unread count %s through the transport',
    async (count) => {
      respondWith({ code: 200, data: count })
      expect(parseUnreadCount(await api.getUnreadCount())).toBe(count)
    }
  )
  it.each([204])('does not treat a preserved %s response as a valid count', async (code) => {
    respondWith({ code, data: 12 })
    const response = await api.getUnreadCount()
    expect(() => parseUnreadCount(response)).toThrow('未读预警数量请求未成功')
  })
  it.each([
    [
      'getAlerts',
      [{ page: 1 }],
      { records: [{ id: 1, symbol: 'BTC-USDT' }], total: 1, current: 1, size: 20 }
    ],
    ['getAlertDetail', [1], { id: 1, symbol: 'BTC-USDT', isRead: false }],
    ['getUnreadCount', [], 0],
    ['getAlertStats', [], { unreadCount: 0, byType: [], bySeverity: [] }],
    ['markAlertAsRead', [1], null],
    ['resolveAlert', [1], null],
    ['deleteAlert', [1], null],
    ['batchMarkAsRead', [[1, 2]], { total: 2, success: 1 }],
    ['batchDeleteAlerts', [[1, 2]], { total: 2, success: 0 }],
    ['deleteExpiredAlerts', [30], { deleted: 0, keepDays: 30 }]
  ])('%s preserves the envelope and endpoint-specific payload', async (name, args, data) => {
    const envelope = { code: 200, message: 'success', data }
    respondWith(envelope)
    expect(await api[name](...args)).toEqual(envelope)
  })

  it.each([204])('preserves controlled code %s for the workspace to handle', async (code) => {
    const envelope = { code, message: 'controlled response', data: null }
    respondWith(envelope)
    expect(await api.getAlerts({})).toEqual(envelope)
  })

  it('rejects an unsuccessful business operation instead of claiming a null success', async () => {
    respondWith({ code: 500, message: 'operation failed', data: null })
    await expect(api.markAlertAsRead(1)).rejects.toThrow('operation failed')
  })

  it.each([401, 403])('rejects permission code %s for reads and mutations', async (code) => {
    respondWith({ code, data: null })
    for (const name of ['getAlerts', 'markAlertAsRead', 'resolveAlert', 'deleteAlert']) {
      await expect(api[name](1)).rejects.toMatchObject({ status: code })
    }
  })
})
