import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import AlertsWorkspace from './AlertsWorkspace.vue'

const alertApi = vi.hoisted(() => ({
  getAlerts: vi.fn(),
  markAlertAsRead: vi.fn(),
  resolveAlert: vi.fn(),
  batchMarkAsRead: vi.fn(),
  deleteAlert: vi.fn(),
  batchDeleteAlerts: vi.fn(),
  deleteExpiredAlerts: vi.fn(),
  getAlertNotificationOverview: vi.fn(),
  markAlertNotificationRead: vi.fn(),
  retryFailedAlertNotifications: vi.fn()
}))

const websocketState = vi.hoisted(() => ({
  handlers: new Map()
}))

vi.mock('@/api/alert', () => alertApi)
vi.mock('@/stores', () => ({
  useAppStore: () => ({
    wsConnected: true,
    wsReconnecting: false
  })
}))
vi.mock('vue-router', () => ({
  useRouter: () => ({
    push: vi.fn()
  })
}))
vi.mock('@/utils/websocket', () => ({
  onWebSocketEvent: (event, callback) => {
    websocketState.handlers.set(event, callback)
  },
  offWebSocketEvent: (event) => {
    websocketState.handlers.delete(event)
  }
}))

const PageShellStub = {
  template: '<main><slot name="actions" /><slot name="meta" /><slot /></main>'
}

const AlertsStatsBarStub = {
  props: [
    'wsConnected',
    'wsReconnecting',
    'pagination',
    'unreadCount',
    'todayAlerts',
    'lifecycleCounts',
    'suppressedCount',
    'severityCounts'
  ],
  template:
    '<section>stats {{ pagination.total }} unread {{ unreadCount }} high {{ severityCounts.HIGH }}</section>'
}

const AlertNotificationRoutingPanelStub = {
  props: ['data'],
  template: '<section>notification {{ data.summary?.pending || 0 }}</section>'
}

const AlertsManagementCardStub = {
  props: ['alertList'],
  template:
    '<section><article v-for="alert in alertList" :key="alert.id">{{ alert.symbol }} {{ alert.metadata?.brief?.summary || "" }}</article></section>'
}

describe('AlertsWorkspace', () => {
  beforeEach(() => {
    for (const mock of Object.values(alertApi)) {
      mock.mockReset()
    }
    websocketState.handlers.clear()
  })

  it('loads alert stats, notification overview, and merges alert brief updates', async () => {
    alertApi.getAlerts.mockResolvedValue({
      records: [
        {
          id: 1,
          alertId: 'alert-1',
          symbol: 'BTC-USDT',
          severity: 'HIGH',
          isRead: false,
          lifecycleStatus: 'OPEN',
          triggerTime: new Date().toISOString(),
          dedupCount: 3
        }
      ],
      total: 1
    })
    alertApi.getAlertNotificationOverview.mockResolvedValue({
      data: {
        summary: { pending: 2 },
        subscriptions: [],
        channels: [],
        deliveries: []
      }
    })

    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: {
          PageShell: PageShellStub,
          AlertsStatsBar: AlertsStatsBarStub,
          AlertNotificationRoutingPanel: AlertNotificationRoutingPanelStub,
          AlertsManagementCard: AlertsManagementCardStub,
          AlertsDetailDialog: { template: '<section />' },
          WhyDrawer: { template: '<section />' },
          ChatPanel: { template: '<section />' },
          'el-button': { template: '<button><slot /></button>' }
        }
      }
    })

    await flushPromises()

    expect(alertApi.getAlerts).toHaveBeenCalledWith({
      current: 1,
      size: 20,
      orderBy: 'trigger_time',
      orderDirection: 'desc'
    })
    expect(alertApi.getAlertNotificationOverview).toHaveBeenCalledWith(20)
    expect(wrapper.text()).toContain('stats 1 unread 1 high 1')
    expect(wrapper.text()).toContain('notification 2')
    expect(wrapper.text()).toContain('BTC-USDT')

    websocketState.handlers.get('alertBrief')?.({
      alertId: 'alert-1',
      summary: 'brief evidence merged',
      evidenceRefs: []
    })
    await flushPromises()

    expect(wrapper.text()).toContain('brief evidence merged')
  })
})
