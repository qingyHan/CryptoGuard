import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({ default: request }))

describe('alert API request contracts', () => {
  it('preserves page-owned feedback through read endpoints', async () => {
    request.mockResolvedValue({ code: 200, data: {} })
    const api = await import('./alert')
    await api.getAlerts({ current: 1 }, { errorFeedback: 'inline' })
    expect(request).toHaveBeenLastCalledWith({
      url: '/alerts',
      method: 'get',
      params: { current: 1 },
      errorFeedback: 'inline'
    })
    await api.getUnreadCount({ errorFeedback: 'inline' })
    expect(request).toHaveBeenLastCalledWith({
      url: '/alerts/unread/count',
      method: 'get',
      errorFeedback: 'inline'
    })
  })
  beforeEach(() => request.mockReset())

  it('keeps alert query and lifecycle endpoints explicit', async () => {
    request.mockResolvedValue({})
    const api = await import('./alert')
    await api.getAlerts({ page: 2, size: 20, status: 'OPEN' })
    await api.getAlertDetail('a1')
    await api.markAlertAsRead('a1')
    await api.resolveAlert('a1')
    await api.batchMarkAsRead(['a1', 2])
    await api.getUnreadCount()
    await api.getAlertStats()
    await api.deleteAlert('a1')
    await api.batchDeleteAlerts(['a1'])
    await api.deleteExpiredAlerts(14)
    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/alerts',
      method: 'get',
      params: { page: 2, size: 20, status: 'OPEN' }
    })
    expect(request).toHaveBeenNthCalledWith(5, {
      url: '/alerts/batch-read',
      method: 'put',
      data: ['a1', 2]
    })
    expect(request).toHaveBeenNthCalledWith(10, {
      url: '/alerts/expired',
      method: 'delete',
      params: { days: 14 }
    })
  })

  it('separates notification read, retry and rule-management operations', async () => {
    request.mockResolvedValue({})
    const api = await import('./alert')
    await api.getAlertNotificationOverview(10)
    await api.markAlertNotificationRead(4)
    await api.retryFailedAlertNotifications(5)
    await api.listAlertNotificationRules()
    await api.saveAlertNotificationRule({ channel: 'WEBHOOK', enabled: true })
    await api.deleteAlertNotificationRule(9)
    expect(request).toHaveBeenNthCalledWith(1, {
      url: '/alerts/notifications/overview',
      method: 'get',
      params: { limit: 10 }
    })
    expect(request).toHaveBeenNthCalledWith(3, {
      url: '/alerts/notifications/retry-failed',
      method: 'post',
      params: { limit: 5 }
    })
    expect(request).toHaveBeenNthCalledWith(5, {
      url: '/alerts/notifications/rules',
      method: 'post',
      data: { channel: 'WEBHOOK', enabled: true }
    })
  })
})
