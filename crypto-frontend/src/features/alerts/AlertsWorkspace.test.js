import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { nextTick } from 'vue'
import AlertsWorkspace from './AlertsWorkspace.vue'
import { ElMessage, ElMessageBox } from 'element-plus'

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
  props: ['data', 'dataState'],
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
  it('keeps draft edits out of refresh and paging', async () => {
    alertApi.getAlerts.mockResolvedValue({ records: [{ id: 1 }], total: 1 })
    alertApi.getAlertNotificationOverview.mockResolvedValue({ summary: {} })
    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: { PageShell: PageShellStub, AlertsManagementCard: AlertsManagementCardStub }
      }
    })
    await flushPromises()
    wrapper.vm.queryForm.symbol = 'BTC-USDT'
    await wrapper.vm.loadAlerts()
    expect(alertApi.getAlerts.mock.lastCall[0]).not.toHaveProperty('symbol')
    wrapper.vm.handleQuery()
    await flushPromises()
    expect(wrapper.vm.submittedQuery.symbol).toBe('BTC-USDT')
    wrapper.vm.queryForm.symbol = 'ETH-USDT'
    wrapper.vm.handlePageChange(2)
    await flushPromises()
    expect(alertApi.getAlerts.mock.lastCall[0]).toMatchObject({ symbol: 'BTC-USDT', current: 2 })
    expect(wrapper.vm.hasPendingFilters).toBe(true)
    wrapper.vm.handleSizeChange(50)
    await flushPromises()
    expect(alertApi.getAlerts.mock.lastCall[0]).toMatchObject({
      symbol: 'BTC-USDT',
      current: 1,
      size: 50
    })
    wrapper.vm.queryForm.severity = 'HIGH'
    wrapper.vm.clearSubmittedFilter('symbol')
    await flushPromises()
    expect(alertApi.getAlerts.mock.lastCall[0]).not.toHaveProperty('severity')
    expect(wrapper.vm.queryForm.severity).toBe('HIGH')
    wrapper.unmount()
  })

  it('clears obsolete rows and selection and ignores late or unmounted replies', async () => {
    alertApi.getAlerts.mockResolvedValue({ records: [{ id: 1 }], total: 1 })
    alertApi.getAlertNotificationOverview.mockResolvedValue({ summary: {} })
    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: { PageShell: PageShellStub, AlertsManagementCard: AlertsManagementCardStub }
      }
    })
    await flushPromises()
    wrapper.vm.selectedAlerts = [{ id: 1 }]
    let finishOld
    alertApi.getAlerts.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishOld = resolve
        })
    )
    const oldRequest = wrapper.vm.loadAlerts()
    expect(wrapper.vm.alertList).toEqual([])
    expect(wrapper.vm.selectedAlerts).toEqual([])
    expect(wrapper.vm.pagination.total).toBe(0)
    alertApi.getAlerts.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.loadAlerts()
    finishOld({ records: [{ id: 99 }], total: 99 })
    await oldRequest
    expect(wrapper.vm.alertList).toEqual([])
    expect(wrapper.vm.loadError).toBe('offline')
    alertApi.getAlerts.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishOld = resolve
        })
    )
    const vm = wrapper.vm
    const unmountedRequest = vm.loadAlerts()
    wrapper.unmount()
    finishOld({ records: [{ id: 100 }], total: 100 })
    await unmountedRequest
    expect(vm.alertList).toEqual([])
  })

  it('reports real batch counts and clears restricted alert snapshots', async () => {
    const success = vi.spyOn(ElMessage, 'success').mockImplementation(() => ({}))
    const warning = vi.spyOn(ElMessage, 'warning').mockImplementation(() => ({}))
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm')
    alertApi.getAlerts.mockResolvedValue({
      data: { records: [{ id: 1, symbol: 'PRIVATE' }], total: 1 }
    })
    alertApi.getAlertNotificationOverview.mockResolvedValue({ data: { summary: {} } })
    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: {
          PageShell: PageShellStub,
          AlertsStatsBar: AlertsStatsBarStub,
          AlertsManagementCard: AlertsManagementCardStub
        }
      }
    })
    await flushPromises()
    wrapper.vm.selectedAlerts = [{ id: 1 }, { id: 2 }]
    alertApi.batchMarkAsRead.mockResolvedValue({ code: 200, data: { total: 2, success: 1 } })
    await wrapper.vm.markAllRead()
    expect(warning).toHaveBeenCalledWith(expect.stringContaining('1/2'))
    alertApi.deleteExpiredAlerts.mockResolvedValue({
      code: 200,
      data: { deleted: 7, keepDays: 30 }
    })
    await wrapper.vm.cleanExpired()
    expect(success).toHaveBeenCalledWith('成功清理 7 条过期预警')
    alertApi.getAlerts.mockRejectedValue({ status: 403 })
    await wrapper.vm.loadAlerts()
    expect(wrapper.vm.alertList).toEqual([])
    expect(wrapper.vm.selectedAlerts).toEqual([])
    expect(wrapper.vm.pagination.total).toBe(0)
    wrapper.unmount()
    success.mockRestore()
    warning.mockRestore()
    confirm.mockRestore()
  })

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
          CopilotLaunchButton: { props: ['context'], template: '<button>智能研判</button>' },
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
    expect(wrapper.findComponent(AlertsManagementCardStub).props('hasActiveFilters')).toBe(false)

    websocketState.handlers.get('alertBrief')?.({
      alertId: 'alert-1',
      summary: 'brief evidence merged',
      evidenceRefs: []
    })
    await flushPromises()

    expect(wrapper.text()).toContain('brief evidence merged')
  })

  it('rejects malformed alert pages instead of presenting them as empty success', async () => {
    alertApi.getAlerts.mockResolvedValue({ data: { records: {} } })
    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: {
          PageShell: PageShellStub,
          AlertsStatsBar: AlertsStatsBarStub,
          AlertNotificationRoutingPanel: AlertNotificationRoutingPanelStub,
          AlertsManagementCard: AlertsManagementCardStub,
          AlertsDetailDialog: { template: '<section />' },
          WhyDrawer: WhyDrawerStub,
          CopilotLaunchButton: { template: '<button />' }
        }
      }
    })
    await flushPromises()
    expect(wrapper.find('[data-state]').attributes('data-state')).toBe('error')
    expect(wrapper.vm.loadError).toBe('预警分页响应格式无效')
    wrapper.unmount()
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
          CopilotLaunchButton: { props: ['context'], template: '<button>智能研判</button>' },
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
      timestamp: '2026-07-30T12:00:00',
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
    routerPush.mockClear()
    wrapper.vm.handleWhyDrilldown({ symbol: 'ETH-USDT', timestamp: 'invalid' })
    expect(routerPush).not.toHaveBeenCalled()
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
          CopilotLaunchButton: { props: ['context'], template: '<button>智能研判</button>' },
          'el-button': { template: '<button><slot /></button>' }
        }
      }
    })
    await flushPromises()

    expect(wrapper.findComponent(AlertsManagementCardStub).props('loadError')).toBe(
      'alerts unavailable'
    )
  })

  it('keeps first-load failure separate and reloads without replaying notifications', async () => {
    alertApi.getAlerts.mockResolvedValue({ records: [], total: 0 })
    alertApi.getAlertNotificationOverview.mockRejectedValue(new Error('routing unavailable'))

    const wrapper = shallowMount(AlertsWorkspace, {
      global: {
        stubs: {
          PageShell: PageShellStub,
          AlertsStatsBar: AlertsStatsBarStub,
          AlertNotificationRoutingPanel: AlertNotificationRoutingPanelStub,
          AlertsManagementCard: AlertsManagementCardStub,
          AlertsDetailDialog: { template: '<section />' },
          WhyDrawer: WhyDrawerStub,
          CopilotLaunchButton: { props: ['context'], template: '<button>智能研判</button>' },
          'el-button': { template: '<button><slot /></button>' }
        }
      }
    })
    await flushPromises()

    expect(
      wrapper.findComponent(AlertNotificationRoutingPanelStub).props('dataState')
    ).toMatchObject({
      state: 'error',
      retryable: true,
      errorCode: 'alert_notification_overview_unavailable'
    })
    const panel = wrapper.findComponent(AlertNotificationRoutingPanelStub)
    const snapshot = { summary: { recentDelivered: 7 }, deliveries: [] }
    alertApi.getAlertNotificationOverview.mockResolvedValue(snapshot)
    panel.vm.$emit('reload')
    await flushPromises()
    expect(panel.props('dataState').state).toBe('success')
    expect(panel.props('data').summary.recentDelivered).toBe(7)
    expect(alertApi.retryFailedAlertNotifications).not.toHaveBeenCalled()

    alertApi.getAlertNotificationOverview.mockRejectedValue(new Error('refresh failed'))
    panel.vm.$emit('reload')
    await flushPromises()
    expect(panel.props('dataState').state).toBe('degraded')
    expect(panel.props('data').summary.recentDelivered).toBe(7)

    let finishOld
    alertApi.getAlertNotificationOverview.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishOld = resolve
        })
    )
    panel.vm.$emit('reload')
    await nextTick()
    expect(panel.props('dataState').state).toBe('loading')
    alertApi.getAlertNotificationOverview.mockResolvedValue({ summary: { recentDelivered: 9 } })
    panel.vm.$emit('reload')
    await flushPromises()
    finishOld({ summary: { recentDelivered: 1 } })
    await flushPromises()
    expect(panel.props('data').summary.recentDelivered).toBe(9)

    alertApi.getAlertNotificationOverview.mockResolvedValue(null)
    panel.vm.$emit('reload')
    await flushPromises()
    expect(panel.props('dataState').state).toBe('degraded')
    expect(panel.props('data').summary.recentDelivered).toBe(9)
    for (const response of [
      { code: 200, data: null },
      { code: 204, data: null },
      { unrelated: true }
    ]) {
      alertApi.getAlertNotificationOverview.mockResolvedValue(response)
      panel.vm.$emit('reload')
      await flushPromises()
      expect(panel.props('dataState').state).toBe('degraded')
      expect(panel.props('data').summary.recentDelivered).toBe(9)
    }

    const success = vi.spyOn(ElMessage, 'success').mockImplementation(() => ({}))
    const errorToast = vi.spyOn(ElMessage, 'error').mockImplementation(() => ({}))
    const callsBefore = alertApi.getAlertNotificationOverview.mock.calls.length
    alertApi.markAlertNotificationRead.mockResolvedValue({ code: 403, data: null })
    panel.vm.$emit('read', 1)
    await flushPromises()
    expect(success).not.toHaveBeenCalled()
    for (const response of [
      { code: 401, data: null },
      { code: 200, data: null },
      { scanned: 1, delivered: 2 }
    ]) {
      alertApi.retryFailedAlertNotifications.mockResolvedValue(response)
      panel.vm.$emit('retry')
      await flushPromises()
      expect(success).not.toHaveBeenCalled()
    }
    expect(alertApi.getAlertNotificationOverview).toHaveBeenCalledTimes(callsBefore)
    alertApi.retryFailedAlertNotifications.mockResolvedValue({
      code: 200,
      data: { scanned: 0, delivered: 0 }
    })
    panel.vm.$emit('retry')
    await flushPromises()
    expect(success).toHaveBeenCalledWith('已重试 0 条，成功 0 条')
    success.mockRestore()
    errorToast.mockRestore()

    alertApi.getAlertNotificationOverview.mockResolvedValue({ code: 403, data: null })
    panel.vm.$emit('reload')
    await flushPromises()
    expect(panel.props('dataState')).toMatchObject({
      state: 'permission-denied',
      data: null,
      retryable: false
    })
    expect(panel.props('data').deliveries).toEqual([])
    expect(panel.props('data').summary).toEqual({})
    alertApi.getAlertNotificationOverview.mockResolvedValue({
      code: 200,
      data: { summary: { recentDelivered: 2 } }
    })
    panel.vm.$emit('reload')
    await flushPromises()
    expect(panel.props('dataState').state).toBe('success')
    alertApi.getAlertNotificationOverview.mockRejectedValue({ response: { status: 401 } })
    panel.vm.$emit('reload')
    await flushPromises()
    expect(panel.props('dataState').state).toBe('permission-denied')
    expect(panel.props('data').summary).toEqual({})
    wrapper.unmount()
  })
})
