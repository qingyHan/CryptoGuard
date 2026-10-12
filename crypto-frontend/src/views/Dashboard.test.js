import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick } from 'vue'
import DashboardOptimized from '@/features/dashboard/DashboardWorkspace.vue'
import { useAppStore } from '@/stores'

const marketApi = vi.hoisted(() => ({
  getMarketList: vi.fn(),
  getMarketKline: vi.fn()
}))

const monitorApi = vi.hoisted(() => ({
  getDq: vi.fn(),
  getDqTrend: vi.fn(),
  getSourceHealth: vi.fn(),
  getSourceTrend: vi.fn(),
  getDataFlowOverview: vi.fn(),
  getReleaseGate: vi.fn()
}))

const alertApi = vi.hoisted(() => ({
  getAlerts: vi.fn(),
  getUnreadCount: vi.fn()
}))

const websocketApi = vi.hoisted(() => ({
  getConnectionStatus: vi.fn(),
  subscribeToPriceUpdate: vi.fn(),
  unsubscribeFromPriceUpdate: vi.fn()
}))

vi.mock('@/api/market', () => marketApi)
vi.mock('@/api/monitor', () => monitorApi)
vi.mock('@/api/alert', () => alertApi)
vi.mock('@/utils/websocket', () => websocketApi)

const makeComponent = (name) => ({
  name,
  template:
    '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
})

const makeStaticComponent = (name) => ({
  name,
  template: '<div></div>'
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  'el-row': makeComponent('ElRow'),
  'el-col': makeComponent('ElCol'),
  'el-card': makeComponent('ElCard'),
  'el-tag': makeComponent('ElTag'),
  'el-tooltip': makeComponent('ElTooltip'),
  'el-button': makeComponent('ElButton'),
  'el-button-group': makeComponent('ElButtonGroup'),
  'el-icon': makeComponent('ElIcon'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': makeStaticComponent('ElTableColumn'),
  'el-select': makeComponent('ElSelect'),
  'el-option': makeStaticComponent('ElOption'),
  SymbolSelector: makeComponent('SymbolSelector'),
  LoadErrorPlaceholder: {
    template: '<section><slot /></section>'
  },
  DashboardOverviewStrip: {
    name: 'DashboardOverviewStrip',
    props: ['coreData', 'dataFlow'],
    template: `
      <section>
        <span>{{ Number(coreData.btcPrice).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }) }}</span>
        <span>{{ coreData.btcChange >= 0 ? '+' : '' }}{{ Number(coreData.btcChange || 0).toFixed(2) }}%</span>
        <span>{{ Number(dataFlow.totalProcessed).toLocaleString() }}</span>
      </section>
    `
  },
  DataPipelineBar: makeStaticComponent('DataPipelineBar'),
  DataQualityPanel: {
    props: ['stats', 'sourceHealth', 'incident'],
    template:
      '<section>dq-panel {{ incident?.status || "STARTING" }} {{ incident?.statusReason || "" }} {{ incident?.sourceLabel || "" }}</section>'
  },
  VChart: makeStaticComponent('VChart'),
  BellFilled: makeStaticComponent('BellFilled'),
  Connection: makeStaticComponent('Connection')
}

function mockApiHappyPath() {
  marketApi.getMarketList.mockResolvedValue([
    { symbol: 'BTC-USDT', lastPrice: 100, change24h: 1.25, volume24h: 1000 },
    { symbol: 'ETH-USDT', lastPrice: 200, change24h: -0.5, volume24h: 500 }
  ])
  alertApi.getUnreadCount.mockResolvedValue(0)
  marketApi.getMarketKline.mockResolvedValue({
    data: [
      { openTime: '2026-04-17T00:00:00Z', open: 1, high: 2, low: 0.5, close: 1.5, volume: 10 },
      { openTime: '2026-04-17T00:01:00Z', open: 1.5, high: 2.2, low: 1.2, close: 2.0, volume: 12 }
    ]
  })
  monitorApi.getDq.mockResolvedValue({
    avgScore: 0.98,
    missingRate: 0.01,
    outlierRate: 0.02,
    coverage: 0.99
  })
  monitorApi.getDqTrend.mockResolvedValue([])
  monitorApi.getSourceHealth.mockResolvedValue({
    globalCoverage: 0.99,
    degradedSymbols: 0,
    healthySymbols: 2,
    activeSymbols: 2,
    expectedSources: 3,
    status: 'RUNNING'
  })
  monitorApi.getSourceTrend.mockResolvedValue([])
  monitorApi.getDataFlowOverview.mockResolvedValue({
    kafka: {
      messagesReceived: 100,
      messagesPerSecond: 10,
      consumerLag: 0,
      status: 'RUNNING'
    },
    flink: {
      recordsProcessed: 100,
      status: 'RUNNING'
    },
    clickhouse: {
      recordsWritten: 100
    }
  })
  monitorApi.getReleaseGate.mockResolvedValue({
    status: 'PASS',
    dqQuarantine: {
      incidentStatus: 'PASS',
      incidentReason: 'stable'
    }
  })
  alertApi.getAlerts.mockResolvedValue({
    total: 1,
    records: [
      {
        id: 1,
        severity: 'HIGH',
        isRead: false,
        triggerTime: '2026-04-17T00:00:00Z'
      }
    ]
  })
}

async function mountDashboard({
  wsConnected = false,
  websocketOnline = false,
  subscribeReturn = true,
  overviewOverride = null,
  releaseGateOverride = null,
  releaseGateReject = null,
  setupMocks = () => {}
} = {}) {
  mockApiHappyPath()
  if (overviewOverride) {
    monitorApi.getDataFlowOverview.mockResolvedValue(overviewOverride)
  }
  if (releaseGateReject) {
    monitorApi.getReleaseGate.mockRejectedValue(releaseGateReject)
  }
  if (releaseGateOverride) {
    monitorApi.getReleaseGate.mockResolvedValue(releaseGateOverride)
  }
  setupMocks()
  websocketApi.getConnectionStatus.mockReturnValue(websocketOnline)
  websocketApi.subscribeToPriceUpdate.mockImplementation((symbol, callback) => {
    if (!subscribeReturn) {
      return null
    }
    return {
      symbol,
      callback,
      unsubscribe: vi.fn()
    }
  })

  const pinia = createPinia()
  setActivePinia(pinia)
  const appStore = useAppStore()
  appStore.setWsConnected(wsConnected)

  const wrapper = shallowMount(DashboardOptimized, {
    global: {
      plugins: [pinia],
      stubs,
      mocks: {
        $router: {
          push: vi.fn()
        }
      }
    }
  })

  await flushPromises()
  await nextTick()
  return { wrapper, appStore }
}

describe('Dashboard view', () => {
  it('shares global health across all monitored services, including sources and storage', async () => {
    const { wrapper, appStore } = await mountDashboard()
    const strip = () => wrapper.findComponent({ name: 'DashboardOverviewStrip' })
    for (const key of Object.keys(appStore.serviceStatus)) {
      appStore.updateServiceStatus(key, 'healthy')
    }
    await nextTick()
    expect(strip().attributes('system-status-type')).toBe('success')
    for (const key of ['sources', 'clickhouse']) {
      for (const status of ['warning', 'error', 'unknown']) {
        appStore.updateServiceStatus(key, status)
        await nextTick()
        expect(strip().attributes('system-status-type')).toBe(
          status === 'unknown' ? 'info' : 'warning'
        )
        expect(strip().attributes('system-status-text')).not.toContain('正常')
      }
      appStore.updateServiceStatus(key, 'healthy')
      await nextTick()
      expect(strip().attributes('system-status-type')).toBe('success')
    }
    wrapper.unmount()
  })

  it('uses page-owned feedback for every Dashboard read and updates polling degradation and recovery', async () => {
    const { wrapper } = await mountDashboard()
    for (const api of [
      ...Object.values(marketApi),
      ...Object.values(monitorApi),
      ...Object.values(alertApi)
    ]) {
      expect(api.mock.calls[0].at(-1)).toEqual({ errorFeedback: 'inline' })
    }
    marketApi.getMarketList.mockRejectedValue(new Error('sensitive upstream detail'))
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(wrapper.vm.loadWarning).toContain('市场价格')
    expect(wrapper.vm.loadWarning).not.toContain('sensitive')
    expect(wrapper.vm.dashboardState.state).toBe('degraded')
    marketApi.getMarketList.mockResolvedValue([{ symbol: 'BTC-USDT', price: 123 }])
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(wrapper.vm.loadWarning).toBe('')
    expect(wrapper.vm.dashboardState.state).toBe('success')
    wrapper.unmount()
  })

  it('keeps independent monitor reads and their failures visible when overview fails', async () => {
    const { wrapper } = await mountDashboard()
    monitorApi.getDataFlowOverview.mockRejectedValue(new Error('overview offline'))
    monitorApi.getDq.mockRejectedValue({ response: { status: 403 } })
    for (const api of [monitorApi.getDq, monitorApi.getSourceHealth, monitorApi.getReleaseGate])
      api.mockClear()
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(monitorApi.getDq).toHaveBeenCalledOnce()
    expect(monitorApi.getSourceHealth).toHaveBeenCalledOnce()
    expect(monitorApi.getReleaseGate).toHaveBeenCalledOnce()
    expect(wrapper.vm.loadWarning).toContain('数据流')
    expect(wrapper.vm.loadWarning).toContain('DQ 指标（无权访问）')
    monitorApi.getDataFlowOverview.mockResolvedValue({})
    monitorApi.getDq.mockResolvedValue({ avgScore: 0 })
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(wrapper.vm.loadWarning).toBe('')
    wrapper.unmount()
  })

  it('clears trend snapshots on a confirmed empty response and keeps failed requests visible', async () => {
    const { wrapper } = await mountDashboard({
      setupMocks: () => {
        monitorApi.getDqTrend.mockResolvedValue([{ ts: '2026-09-17T00:00:00Z', avg_score: 0.9 }])
        monitorApi.getSourceTrend.mockResolvedValue([
          { ts: '2026-09-17T00:00:00Z', global_coverage: 1 }
        ])
      }
    })
    monitorApi.getDqTrend.mockResolvedValue([])
    monitorApi.getSourceTrend.mockRejectedValue(new Error('offline'))
    await vi.advanceTimersByTimeAsync(30000)
    expect(wrapper.vm.dqTrend).toEqual([])
    expect(wrapper.vm.sourceTrend).toHaveLength(1)
    expect(wrapper.vm.loadWarning).toContain('多源覆盖趋势')
    monitorApi.getSourceTrend.mockRejectedValue({ status: 403 })
    await vi.advanceTimersByTimeAsync(30000)
    expect(wrapper.vm.sourceTrend).toEqual([])
    expect(wrapper.vm.loadWarning).toContain('无权访问')
    wrapper.unmount()
  })

  it.each(['resolve', 'reject'])('ignores initial work that %s after unmount', async (outcome) => {
    const pending = []
    const { wrapper, appStore } = await mountDashboard({
      wsConnected: true,
      websocketOnline: true,
      setupMocks: () => {
        for (const [api, payload] of [
          [marketApi.getMarketList, [{ symbol: 'BTC-USDT', price: 900 }]],
          [marketApi.getMarketKline, { data: [{ openTime: '2026-09-17T00:00:00Z', close: 900 }] }],
          [alertApi.getAlerts, { records: [{ id: 999, severity: 'HIGH' }], total: 1 }],
          [monitorApi.getDataFlowOverview, { kafka: { status: 'RUNNING', messagesReceived: 900 } }],
          [monitorApi.getDqTrend, []],
          [monitorApi.getSourceTrend, []]
        ]) {
          api.mockImplementation(
            () => new Promise((resolve, reject) => pending.push({ resolve, reject, payload }))
          )
        }
      }
    })
    expect(pending).toHaveLength(6)
    wrapper.unmount()
    const createInterval = vi.spyOn(globalThis, 'setInterval')
    const updatePrice = vi.spyOn(appStore, 'updatePrice')
    const updateStatus = vi.spyOn(appStore, 'updateServiceStatus')
    const addAlert = vi.spyOn(appStore, 'addAlert')
    pending.forEach((task) =>
      outcome === 'resolve'
        ? task.resolve(task.payload)
        : task.reject(Object.assign(new Error('late denial'), { response: { status: 403 } }))
    )
    await flushPromises()
    await nextTick()
    expect(updatePrice).not.toHaveBeenCalled()
    expect(updateStatus).not.toHaveBeenCalled()
    expect(addAlert).not.toHaveBeenCalled()
    expect(alertApi.getUnreadCount).not.toHaveBeenCalled()
    expect(monitorApi.getDq).not.toHaveBeenCalled()
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalled()
    expect(createInterval).not.toHaveBeenCalled()
    createInterval.mockRestore()
  })

  it('does not let queued websocket callbacks update a departed page', async () => {
    const { wrapper, appStore } = await mountDashboard({ wsConnected: true, websocketOnline: true })
    const subscription = websocketApi.subscribeToPriceUpdate.mock.results[0].value
    wrapper.unmount()
    const updatePrice = vi.spyOn(appStore, 'updatePrice')
    subscription.callback({ symbol: 'BTC-USDT', price: 999 })
    expect(subscription.unsubscribe).toHaveBeenCalledOnce()
    expect(updatePrice).not.toHaveBeenCalled()
  })

  it.each([
    ['unread', 'resolve'],
    ['unread', 'reject'],
    ['dq', 'resolve'],
    ['dq', 'reject'],
    ['health', 'resolve'],
    ['health', 'reject'],
    ['gate', 'resolve'],
    ['gate', 'reject']
  ])('stops a departed page at the pending %s stage on %s', async (stage, outcome) => {
    const api = {
      unread: alertApi.getUnreadCount,
      dq: monitorApi.getDq,
      health: monitorApi.getSourceHealth,
      gate: monitorApi.getReleaseGate
    }[stage]
    let resolveStage
    let rejectStage
    const { wrapper, appStore } = await mountDashboard({
      setupMocks: () =>
        api.mockImplementation(
          () =>
            new Promise((resolve, reject) => {
              resolveStage = resolve
              rejectStage = reject
            })
        )
    })
    expect(resolveStage).toBeTypeOf('function')
    const incident = wrapper.vm.dqIncident
    const initialIncident = { ...incident }
    const calls = [monitorApi.getDq, monitorApi.getSourceHealth, monitorApi.getReleaseGate].map(
      (fn) => fn.mock.calls.length
    )
    wrapper.unmount()
    const updateStatus = vi.spyOn(appStore, 'updateServiceStatus')
    const setUnread = vi.spyOn(appStore, 'setUnreadCount')
    if (outcome === 'reject') rejectStage(new Error('late failure'))
    else
      resolveStage(
        stage === 'unread'
          ? 99
          : { globalCoverage: 0, degradedSymbols: 9, dqQuarantine: { incidentStatus: 'FAIL' } }
      )
    await flushPromises()
    expect(updateStatus).not.toHaveBeenCalled()
    expect(setUnread).not.toHaveBeenCalled()
    expect(incident).toEqual(initialIncident)
    expect(
      [monitorApi.getDq, monitorApi.getSourceHealth, monitorApi.getReleaseGate].map(
        (fn) => fn.mock.calls.length
      )
    ).toEqual(calls)
    expect(vi.getTimerCount()).toBe(0)
  })

  it('does not let a late permission denial erase a new page quote', async () => {
    const { wrapper, appStore } = await mountDashboard()
    let rejectMarket
    marketApi.getMarketList.mockImplementation(
      () =>
        new Promise((_, reject) => {
          rejectMarket = reject
        })
    )
    const retry = wrapper.vm.retryLoad()
    await flushPromises()
    wrapper.unmount()
    appStore.updatePrice('BTC-USDT', { price: 888 })
    rejectMarket({ response: { status: 403 } })
    await retry
    expect(appStore.realtimePrices.get('BTC-USDT').price).toBe(888)
  })

  it('deduplicates pending trend refreshes and still accepts a shared pending kline result', async () => {
    const { wrapper } = await mountDashboard()
    let resolveKline
    marketApi.getMarketKline.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveKline = resolve
        })
    )
    monitorApi.getDqTrend.mockImplementation(() => new Promise(() => {}))
    monitorApi.getSourceTrend.mockImplementation(() => new Promise(() => {}))
    monitorApi.getDqTrend.mockClear()
    monitorApi.getSourceTrend.mockClear()
    await vi.advanceTimersByTimeAsync(90_000)
    expect(monitorApi.getDqTrend).toHaveBeenCalledOnce()
    expect(monitorApi.getSourceTrend).toHaveBeenCalledOnce()
    resolveKline({ data: [{ openTime: '2026-09-17T00:00:00Z', close: 777 }] })
    await flushPromises()
    expect(wrapper.vm.klineData[0].close).toBe(777)
    wrapper.unmount()
  })

  it('preserves real zeros, clears missing quotes, and marks failed cached quotes as stale', async () => {
    const { wrapper, appStore } = await mountDashboard()
    marketApi.getMarketList.mockResolvedValue([
      { symbol: 'BTC-USDT', price: 100, change24h: 0, volume24h: 0 }
    ])
    await wrapper.vm.retryLoad()
    expect(wrapper.vm.coreData.btcChange).toBe(0)
    expect(wrapper.vm.coreData.btcVolume).toBe(0)
    expect(wrapper.vm.coreData.ethPrice).toBeNull()
    expect(wrapper.vm.coreData.ethState).toBe('empty')
    expect(appStore.realtimePrices.has('ETH-USDT')).toBe(false)
    marketApi.getMarketList.mockRejectedValue(new Error('offline'))
    await wrapper.vm.retryLoad()
    expect(wrapper.vm.coreData.btcPrice).toBe(100)
    expect(wrapper.vm.coreData.btcState).toBe('stale')
    expect(wrapper.vm.coreData.marketRequestDurationMs).toBeNull()
    marketApi.getMarketList.mockResolvedValue([
      { symbol: 'BTC-USDT', price: 101, change24h: null, volume24h: '' }
    ])
    await wrapper.vm.retryLoad()
    expect(wrapper.vm.coreData.btcPrice).toBe(101)
    expect(wrapper.vm.coreData.btcChange).toBeNull()
    expect(wrapper.vm.coreData.btcVolume).toBeNull()
    expect(wrapper.vm.coreData.btcObservedAt).toBeNull()
    wrapper.unmount()
  })

  it.each([401, 403])(
    'clears quotes and shared cache after permission failure %i',
    async (status) => {
      const { wrapper, appStore } = await mountDashboard({
        wsConnected: true,
        websocketOnline: true
      })
      marketApi.getMarketList.mockRejectedValue({ status })
      await wrapper.vm.retryLoad()
      expect(wrapper.vm.coreData.btcPrice).toBeNull()
      expect(wrapper.vm.coreData.btcState).toBe('permission-denied')
      expect(appStore.realtimePrices.has('BTC-USDT')).toBe(false)
      const callback = websocketApi.subscribeToPriceUpdate.mock.calls.find(
        ([symbol]) => symbol === 'BTC-USDT'
      )[1]
      callback({ symbol: 'BTC-USDT', price: 999, timestamp: '2026-09-16T09:00:00Z' })
      expect(wrapper.vm.coreData.btcPrice).toBeNull()
      marketApi.getMarketList.mockRejectedValue(new Error('offline'))
      await wrapper.vm.retryLoad()
      expect(wrapper.vm.coreData.btcState).toBe('permission-denied')
      marketApi.getMarketList.mockResolvedValue([{ symbol: 'BTC-USDT', price: 101 }])
      await wrapper.vm.retryLoad()
      expect(wrapper.vm.coreData.btcState).toBe('success')
      callback({ symbol: 'BTC-USDT', price: 102, change24h: 0 })
      expect(wrapper.vm.coreData.btcPrice).toBe(102)
      expect(wrapper.vm.coreData.btcChange).toBe(0)
      wrapper.unmount()
    }
  )

  it('does not let a late HTTP response overwrite a newer push or reset request duration', async () => {
    const { wrapper, appStore } = await mountDashboard({ wsConnected: true, websocketOnline: true })
    let resolveHttp
    marketApi.getMarketList.mockReturnValue(
      new Promise((resolve) => {
        resolveHttp = resolve
      })
    )
    const refresh = wrapper.vm.retryLoad()
    await flushPromises()
    const callback = websocketApi.subscribeToPriceUpdate.mock.calls.find(
      ([s]) => s === 'BTC-USDT'
    )[1]
    callback({ symbol: 'BTC-USDT', price: 110, change24h: 0, timestamp: '2026-09-16T08:01:00Z' })
    resolveHttp([
      { symbol: 'BTC-USDT', price: 100, change24h: 1, timestamp: '2026-09-16T08:00:00Z' }
    ])
    await refresh
    expect(wrapper.vm.coreData.btcPrice).toBe(110)
    expect(wrapper.vm.coreData.btcChange).toBe(0)
    expect(appStore.realtimePrices.get('BTC-USDT').price).toBe(110)
    callback({ symbol: 'BTC-USDT', price: 111, timestamp: '2026-09-16T08:02:00Z' })
    expect(wrapper.vm.coreData.btcChange).toBeNull()
    wrapper.unmount()
  })
  it.each([{ data: -1 }, { data: false }, { data: 1.5 }, { code: 403, data: 5 }])(
    'keeps the existing unread count on invalid refresh %j',
    async (response) => {
      const { wrapper, appStore } = await mountDashboard()
      appStore.setUnreadCount(9)
      alertApi.getUnreadCount.mockResolvedValue(response)
      await wrapper.vm.retryLoad()
      await flushPromises()
      expect(appStore.unreadAlertCount).toBe(9)
      wrapper.unmount()
    }
  )
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('should reduce market and kline polling cadence when websocket subscriptions are active', async () => {
    await mountDashboard({
      wsConnected: true,
      websocketOnline: true,
      subscribeReturn: true
    })

    expect(websocketApi.subscribeToPriceUpdate).toHaveBeenCalledWith(
      'BTC-USDT',
      expect.any(Function)
    )
    expect(websocketApi.subscribeToPriceUpdate).toHaveBeenCalledWith(
      'ETH-USDT',
      expect.any(Function)
    )
    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(10_000)
    await flushPromises()
    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(20_000)
    await flushPromises()
    expect(marketApi.getMarketList).toHaveBeenCalledTimes(3)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(2)

    await vi.advanceTimersByTimeAsync(30_000)
    await flushPromises()
    // 初始一次和 60 秒轮询一次；数据流刷新不再重复拉取同一预警列表。
    expect(alertApi.getAlerts).toHaveBeenCalledTimes(2)
  })

  it('should keep fallback polling cadence when websocket subscriptions are unavailable', async () => {
    await mountDashboard({
      wsConnected: false,
      websocketOnline: false,
      subscribeReturn: false
    })

    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(3_000)
    await flushPromises()

    expect(marketApi.getMarketList).toHaveBeenCalledTimes(2)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(2)
  })

  it('should apply realtime BTC price updates to the dashboard core card', async () => {
    const { wrapper } = await mountDashboard({
      wsConnected: true,
      websocketOnline: true,
      subscribeReturn: true
    })

    const btcSubscription = websocketApi.subscribeToPriceUpdate.mock.calls.find(
      ([symbol]) => symbol === 'BTC-USDT'
    )
    btcSubscription[1]({
      symbol: 'BTC-USDT',
      price: 12345.67,
      change24h: 3.21
    })
    await nextTick()

    expect(wrapper.text()).toContain('12,345.67')
    expect(wrapper.text()).toContain('+3.21%')
  })

  it('should prefer a running flink job when overview contains canceled historical jobs', async () => {
    const overviewOverride = {
      kafka: {
        messagesReceived: 100,
        messagesPerSecond: 10,
        consumerLag: 0,
        status: 'RUNNING'
      },
      flink: {
        jobs: [
          {
            name: 'DWD ETL Job — ODS→DWD Trade Normalization',
            status: 'CANCELED',
            recordsProcessed: 0
          },
          { name: 'Kline Aggregation Job', status: 'RUNNING', recordsProcessed: 4321 }
        ]
      },
      clickhouse: {
        recordsWritten: 100
      }
    }

    const { wrapper, appStore } = await mountDashboard({
      wsConnected: false,
      websocketOnline: false,
      subscribeReturn: false,
      overviewOverride
    })

    expect(appStore.serviceStatus.flink).toBe('healthy')
    expect(wrapper.text()).toContain('4,321')
  })

  it('should surface release gate DQ incident evidence gaps in the data quality panel', async () => {
    const { wrapper } = await mountDashboard({
      wsConnected: false,
      websocketOnline: false,
      subscribeReturn: false,
      releaseGateOverride: {
        status: 'FAIL',
        dqQuarantine: {
          incidentStatus: 'UNKNOWN',
          incidentReason: 'primaryEvidence=unavailable,error=clickhouse unavailable'
        }
      }
    })

    expect(monitorApi.getReleaseGate).toHaveBeenCalled()
    expect(wrapper.text()).toContain('dq-panel UNKNOWN')
    expect(wrapper.text()).toContain('primaryEvidence=unavailable,error=clickhouse unavailable')
    expect(wrapper.text()).toContain('发布门禁')
  })

  it('should mark release gate DQ readiness as unknown when release gate cannot be read', async () => {
    const { wrapper } = await mountDashboard({
      wsConnected: false,
      websocketOnline: false,
      subscribeReturn: false,
      releaseGateReject: new Error('release gate unavailable')
    })

    expect(monitorApi.getReleaseGate).toHaveBeenCalled()
    expect(wrapper.text()).toContain('dq-panel UNKNOWN')
    expect(wrapper.text()).toContain('releaseGate=unavailable')
    expect(wrapper.text()).toContain('发布门禁')
  })

  it('should mark release gate DQ readiness as unknown when dqQuarantine payload is missing', async () => {
    const { wrapper } = await mountDashboard({
      wsConnected: false,
      websocketOnline: false,
      subscribeReturn: false,
      releaseGateOverride: {
        status: 'PASS'
      }
    })

    expect(monitorApi.getReleaseGate).toHaveBeenCalled()
    expect(wrapper.text()).toContain('dq-panel UNKNOWN')
    expect(wrapper.text()).toContain('releaseGateDqQuarantine=missing')
    expect(wrapper.text()).toContain('发布门禁')
  })

  it('distinguishes partial source degradation from total dashboard failure', async () => {
    const { wrapper } = await mountDashboard()

    marketApi.getMarketList.mockRejectedValue(new Error('market unavailable'))
    await wrapper.vm.retryLoad()
    await flushPromises()
    expect(wrapper.vm.loadError).toBe('')
    expect(wrapper.vm.loadWarning).toContain('市场价格')
    expect(wrapper.vm.loadWarning).toContain('其余可用数据仍保留展示')
    expect(wrapper.vm.dashboardState.state).toBe('degraded')

    marketApi.getMarketKline.mockRejectedValue(new Error('kline unavailable'))
    alertApi.getAlerts.mockRejectedValue(new Error('alerts unavailable'))
    monitorApi.getDataFlowOverview.mockRejectedValue(new Error('pipeline unavailable'))
    monitorApi.getDqTrend.mockRejectedValue(new Error('dq trend unavailable'))
    monitorApi.getSourceTrend.mockRejectedValue(new Error('source trend unavailable'))
    await wrapper.vm.retryLoad()
    expect(wrapper.vm.loadError).toBe('')
    expect(wrapper.vm.dashboardState.state).toBe('degraded')
    for (const api of [
      alertApi.getUnreadCount,
      monitorApi.getDq,
      monitorApi.getSourceHealth,
      monitorApi.getReleaseGate
    ]) {
      api.mockRejectedValue(new Error('independent source unavailable'))
    }
    await wrapper.vm.retryLoad()
    await flushPromises()

    expect(wrapper.vm.loadError).toBe('仪表盘数据源均不可用，请检查核心服务后重试')
    expect(wrapper.vm.dashboardState).toMatchObject({ state: 'error', retryable: true })
    expect(wrapper.vm.loadWarning).toBe('')
  })
})
