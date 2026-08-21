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
  getAlerts: vi.fn()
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
  releaseGateReject = null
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
    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(2)

    await vi.advanceTimersByTimeAsync(30_000)
    await flushPromises()
    expect(alertApi.getAlerts.mock.calls.length).toBeGreaterThanOrEqual(3)
  })

  it('should keep fallback polling cadence when websocket subscriptions are unavailable', async () => {
    await mountDashboard({
      wsConnected: false,
      websocketOnline: false,
      subscribeReturn: false
    })

    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(10_000)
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

    marketApi.getMarketKline.mockRejectedValue(new Error('kline unavailable'))
    alertApi.getAlerts.mockRejectedValue(new Error('alerts unavailable'))
    monitorApi.getDataFlowOverview.mockRejectedValue(new Error('pipeline unavailable'))
    monitorApi.getDqTrend.mockRejectedValue(new Error('dq trend unavailable'))
    monitorApi.getSourceTrend.mockRejectedValue(new Error('source trend unavailable'))
    await wrapper.vm.retryLoad()
    await flushPromises()

    expect(wrapper.vm.loadError).toBe('仪表盘数据源均不可用，请检查核心服务后重试')
    expect(wrapper.vm.loadWarning).toBe('')
  })
})
