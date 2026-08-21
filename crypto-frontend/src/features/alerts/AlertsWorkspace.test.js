import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { nextTick } from 'vue'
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
const routerPush = vi.hoisted(() => vi.fn())
const copilotPrepare = vi.hoisted(() => vi.fn((context) => context))

vi.mock('@/api/alert', () => alertApi)
vi.mock('@/stores', () => ({
  useAppStore: () => ({
    wsConnected: true,
    wsReconnecting: false
  })
}))
vi.mock('vue-router', () => ({
  useRouter: () => ({
    push: routerPush
  })
}))
vi.mock('@/features/copilot/stores/copilotLaunch', () => ({
  useCopilotLaunchStore: () => ({ prepare: copilotPrepare })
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
  props: ['alertList', 'hasActiveFilters', 'loadError'],
  template:
    '<section><article v-for="alert in alertList" :key="alert.id">{{ alert.symbol }} {{ alert.metadata?.brief?.summary || "" }}</article></section>'
}

const WhyDrawerStub = {
  name: 'WhyDrawer',
  props: ['modelValue', 'alertRecord'],
  template: '<section />'
}

describe('AlertsWorkspace', () => {
  beforeEach(() => {
    for (const mock of Object.values(alertApi)) {
      mock.mockReset()
    }
    websocketState.handlers.clear()
    routerPush.mockReset()
    copilotPrepare.mockClear()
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
          WhyDrawer: WhyDrawerStub,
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
    expect(wrapper.findComponent(AlertsManagementCardStub).props('hasActiveFilters')).toBe(false)

    wrapper.vm.queryForm.symbol = 'BTC-USDT'
    await nextTick()
    expect(wrapper.findComponent(AlertsManagementCardStub).props('hasActiveFilters')).toBe(true)

    websocketState.handlers.get('alertBrief')?.({
      alertId: 'alert-1',
      summary: 'brief evidence merged',
      evidenceRefs: []
    })
    await flushPromises()

    expect(wrapper.text()).toContain('brief evidence merged')
  })

  it('routes Why evidence into the global Copilot workspace and preserves Market drilldown', async () => {
    alertApi.getAlerts.mockResolvedValue({ records: [], total: 0 })
    alertApi.getAlertNotificationOverview.mockResolvedValue({
      summary: {},
      subscriptions: [],
      channels: [],
      deliveries: []
    })

    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: {
          PageShell: PageShellStub,
          AlertsStatsBar: AlertsStatsBarStub,
          AlertNotificationRoutingPanel: AlertNotificationRoutingPanelStub,
          AlertsManagementCard: AlertsManagementCardStub,
          AlertsDetailDialog: { template: '<section />' },
          WhyDrawer: WhyDrawerStub,
          'el-button': { template: '<button><slot /></button>' }
        }
      }
    })
    await flushPromises()

    wrapper.vm.handleViewWhy({ id: 42, alertId: 'alert-42', symbol: 'ETH-USDT' })
    wrapper.vm.handleContinueFromWhy({
      alertId: 'alert-42',
      symbol: 'ETH-USDT',
      contextLabel: '来自智能追因 · ETH-USDT · Trace trace-42',
      message: '继续验证证据'
    })
    await nextTick()

    const whyDrawer = wrapper.findComponent(WhyDrawerStub)
    expect(whyDrawer.props('modelValue')).toBe(false)
    expect(copilotPrepare).toHaveBeenCalledWith({
      kind: 'ALERT',
      symbol: 'ETH-USDT',
      alertId: 'alert-42',
      evidenceNodeIds: [],
      sourceRoute: '/alerts',
      label: '来自智能追因 · ETH-USDT · Trace trace-42',
      initialMessage: '继续验证证据'
    })
    expect(routerPush).toHaveBeenCalledWith({
      name: 'Copilot',
      query: {
        context: 'ALERT',
        symbol: 'ETH-USDT',
        alertId: 'alert-42',
        from: '/alerts'
      }
    })

    wrapper.vm.handleWhyDrilldown({
      symbol: 'ETH-USDT',
      timestamp: '2026-07-30T12:00:00Z',
      alertId: 'alert-42',
      nodeId: 'depth-1',
      nodeType: 'ORDERBOOK_SNAPSHOT'
    })
    expect(routerPush).toHaveBeenCalledWith({
      name: 'Market',
      query: {
        symbol: 'ETH-USDT',
        at: String(Date.parse('2026-07-30T12:00:00Z')),
        alertId: 'alert-42',
        evidenceNodeId: 'depth-1',
        evidenceNodeType: 'ORDERBOOK_SNAPSHOT'
      }
    })
  })

  it('passes a persistent retryable error to the alert list instead of presenting failure as empty', async () => {
    alertApi.getAlerts.mockRejectedValue(new Error('alerts unavailable'))
    alertApi.getAlertNotificationOverview.mockResolvedValue({
      summary: {},
      subscriptions: [],
      channels: [],
      deliveries: []
    })

    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: {
          PageShell: PageShellStub,
          AlertsStatsBar: AlertsStatsBarStub,
          AlertNotificationRoutingPanel: AlertNotificationRoutingPanelStub,
          AlertsManagementCard: AlertsManagementCardStub,
          AlertsDetailDialog: { template: '<section />' },
          WhyDrawer: WhyDrawerStub,
          'el-button': { template: '<button><slot /></button>' }
        }
      }
    })
    await flushPromises()

    expect(wrapper.findComponent(AlertsManagementCardStub).props('loadError')).toBe(
      'alerts unavailable'
    )
  })
})
