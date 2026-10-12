import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick, ref } from 'vue'
import { ElMessage } from 'element-plus'
import Market from '@/features/market/MarketWorkspace.vue'
import { useMarketStore } from '@/stores'

const marketApi = vi.hoisted(() => ({
  getMarketList: vi.fn(),
  getMarketKline: vi.fn(),
  getKlineData: vi.fn(),
  getMarketPrice: vi.fn(),
  getMarketSpread: vi.fn()
}))
const routeState = vi.hoisted(() => ({ query: {} }))
const replaceRoute = vi.hoisted(() => vi.fn())

const monitorApi = vi.hoisted(() => ({
  getSourceHealth: vi.fn()
}))

const preferenceApi = vi.hoisted(() => ({
  getUserSymbolPreferences: vi.fn(),
  updateUserSymbolPreferences: vi.fn(),
  addCustomUserSymbolPreference: vi.fn(),
  getUserSupportedQuoteCurrencies: vi.fn()
}))

const websocketApi = vi.hoisted(() => ({
  getConnectionStatus: vi.fn(),
  onWebSocketEvent: vi.fn(),
  offWebSocketEvent: vi.fn(),
  subscribeToPriceUpdate: vi.fn(),
  unsubscribeFromPriceUpdate: vi.fn()
}))

vi.mock('@/api/market', () => marketApi)
vi.mock('@/api/monitor', () => monitorApi)
vi.mock('@/api/userPreference', () => preferenceApi)
vi.mock('@/utils/websocket', () => websocketApi)
vi.mock('@/assets/styles/chartTheme', () => ({
  readChartTokens: () => ({
    'color-up': 'theme-up',
    'color-down': 'theme-down',
    'color-success-hover': 'theme-support',
    'color-warning': 'theme-warning',
    'color-cognition': 'theme-pivot',
    'color-bg-elevated': 'theme-surface'
  })
}))
vi.mock('@/utils/devLog', () => ({
  devError: vi.fn(),
  devLog: vi.fn(),
  devWarn: vi.fn()
}))
vi.mock('vue-router', () => ({
  useRouter: () => ({ replace: replaceRoute }),
  useRoute: () => routeState
}))
vi.mock('@/features/market/composables/useKlineOverlays', () => ({
  useKlineOverlays: () => ({
    showSignals: { value: true },
    showLevels: { value: true },
    signalCount: { value: 0 },
    hasLevels: { value: false },
    fetchOverlays: vi.fn(),
    applyAndForward: vi.fn()
  })
}))
vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessage: {
      warning: vi.fn(),
      success: vi.fn(),
      error: vi.fn()
    }
  }
})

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
  'el-button': makeComponent('ElButton'),
  'el-button-group': makeComponent('ElButtonGroup'),
  'el-card': makeComponent('ElCard'),
  'el-checkbox': makeComponent('ElCheckbox'),
  'el-checkbox-group': makeComponent('ElCheckboxGroup'),
  'el-dialog': makeComponent('ElDialog'),
  'el-icon': makeComponent('ElIcon'),
  'el-input': makeComponent('ElInput'),
  'el-option': makeStaticComponent('ElOption'),
  'el-select': makeComponent('ElSelect'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': makeStaticComponent('ElTableColumn'),
  'el-tag': makeComponent('ElTag'),
  Clock: makeStaticComponent('ClockIcon'),
  Refresh: makeStaticComponent('RefreshIcon'),
  VideoPlay: makeStaticComponent('VideoPlayIcon'),
  VideoPause: makeStaticComponent('VideoPauseIcon'),
  Search: makeStaticComponent('SearchIcon'),
  Setting: makeStaticComponent('SettingIcon'),
  LoadErrorPlaceholder: makeComponent('LoadErrorPlaceholder'),
  MarketTickerGrid: {
    name: 'MarketTickerGrid',
    props: ['items', 'dataState'],
    template: '<section>ticker-grid {{ items.length }}</section>'
  },
  MarketKlineChart: {
    name: 'MarketKlineChart',
    props: ['symbol', 'interval'],
    template: '<section>kline {{ symbol }} {{ interval }}</section>'
  },
  MarketSourceCompareCard: {
    name: 'MarketSourceCompareCard',
    props: ['symbol', 'symbolOptions', 'stats', 'rows', 'dataState'],
    template: '<section>compare {{ symbol }}</section>'
  },
  MarketSummaryStrip: {
    name: 'MarketSummaryStrip',
    props: ['marketCount', 'upCount', 'downCount'],
    template: '<section>summary {{ marketCount }} up {{ upCount }} down {{ downCount }}</section>'
  },
  TimeRangeSelector: makeComponent('TimeRangeSelector')
}

function mockHappyPath() {
  marketApi.getMarketList.mockResolvedValue([
    {
      symbol: 'BTC-USDT',
      lastPrice: 100,
      change24h: 1.25,
      volume24h: 1000
    },
    {
      symbol: 'ETH-USDT',
      lastPrice: 200,
      change24h: -0.4,
      volume24h: 800
    }
  ])
  marketApi.getMarketKline.mockResolvedValue({
    data: [
      {
        openTime: '2026-04-17T00:00:00Z',
        open: 100,
        high: 101,
        low: 99,
        close: 100.5,
        volume: 12
      }
    ]
  })
  marketApi.getMarketPrice.mockResolvedValue({
    symbol: 'BTC-USDT',
    source: 'fused',
    price: 100,
    confidence: 0.95,
    sourcePrices: {
      okx: 100,
      binance: 100.1,
      bybit: 99.9
    },
    sourceWeights: {
      okx: 0.4,
      binance: 0.35,
      bybit: 0.25
    },
    timestamp: '2026-04-17T00:00:00Z'
  })
  marketApi.getMarketSpread.mockResolvedValue({
    symbol: 'BTC-USDT',
    spread: 0.2,
    spreadPercent: 0.2,
    sourcePrices: {
      okx: 100,
      binance: 100.1,
      bybit: 99.9
    },
    timestamp: '2026-04-17T00:00:00Z'
  })
  monitorApi.getSourceHealth.mockResolvedValue({
    status: 'HEALTHY',
    selectedSourceCoverage: 1,
    connectedSources: ['okx', 'binance', 'bybit'],
    selectedSourceConnectivity: {
      okx: { connected: true, activeSymbols: 2 },
      binance: { connected: true, activeSymbols: 2 },
      bybit: { connected: true, activeSymbols: 2 }
    }
  })
  preferenceApi.getUserSymbolPreferences.mockResolvedValue({
    maxSelectable: 20,
    selectedSymbols: ['BTC-USDT', 'ETH-USDT'],
    availableSymbols: [
      { symbol: 'BTC-USDT', displayName: 'BTC-USDT', quoteCurrency: 'USDT' },
      { symbol: 'ETH-USDT', displayName: 'ETH-USDT', quoteCurrency: 'USDT' }
    ]
  })
  preferenceApi.getUserSupportedQuoteCurrencies.mockResolvedValue([{ quoteCurrency: 'USDT' }])
  preferenceApi.updateUserSymbolPreferences.mockResolvedValue({})
  preferenceApi.addCustomUserSymbolPreference.mockResolvedValue({
    addedSymbol: 'SOL-USDT',
    selectedSymbols: ['BTC-USDT', 'ETH-USDT', 'SOL-USDT']
  })
}

async function mountMarket({
  websocketOnline = false,
  subscribeReturn = true,
  pageRefresh = ref(null)
} = {}) {
  mockHappyPath()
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
  const marketStore = useMarketStore()
  marketStore.setSelectedSymbol('BTC-USDT')
  marketStore.setKlineInterval('1h')

  const wrapper = shallowMount(Market, {
    global: {
      plugins: [pinia],
      provide: { pageRefresh },
      stubs
    }
  })

  await flushPromises()
  await nextTick()
  return { wrapper, marketStore }
}

describe('Market view', () => {
  it('同查询刷新保留带提示的快照，切换查询立即隐藏旧数据', async () => {
    const { wrapper } = await mountMarket()
    let resolvePrice
    marketApi.getMarketPrice.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolvePrice = resolve
        })
    )
    const pending = wrapper.vm.refreshSourceComparison()
    await nextTick()
    const card = wrapper.findComponent({ name: 'MarketSourceCompareCard' })
    expect(card.props('dataState').state).toBe('stale')
    expect(card.props('rows')).toHaveLength(3)
    let resolveNew
    marketApi.getMarketPrice.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveNew = resolve
        })
    )
    wrapper.vm.compareSymbol = 'ETH-USDT'
    await nextTick()
    expect(card.props('dataState').state).toBe('loading')
    expect(card.props('rows')).toEqual([])
    resolveNew({ price: 200, sourcePrices: { okx: 200 } })
    await flushPromises()
    resolvePrice({ price: 100, sourcePrices: { okx: 100 } })
    await pending
    expect(card.props('stats').fusedPrice).toBe(200)
    expect(card.props('dataState').state).toBe('success')
    wrapper.unmount()
  })
  it('切换查询不等待旧请求，旧响应不能覆盖新健康状态', async () => {
    const { wrapper } = await mountMarket()
    let resolveOld
    monitorApi.getSourceHealth.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveOld = resolve
        })
    )
    const pending = wrapper.vm.refreshSourceComparison()
    wrapper.vm.compareSymbol = 'ETH-USDT'
    await nextTick()
    await flushPromises()
    expect(marketApi.getMarketPrice).toHaveBeenLastCalledWith(
      'ETH-USDT',
      'fused',
      ['okx', 'binance', 'bybit'],
      { errorFeedback: 'inline' }
    )
    resolveOld({ status: 'UNKNOWN', selectedSourceConnectivity: {} })
    await pending
    expect(wrapper.vm.sourceHealth.status).toBe('HEALTHY')
    wrapper.unmount()
  })
  it('慢速同查询刷新合并，不被后续轮询反复取代', async () => {
    const { wrapper } = await mountMarket()
    let resolveHealth
    monitorApi.getSourceHealth.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveHealth = resolve
        })
    )
    const calls = monitorApi.getSourceHealth.mock.calls.length
    const pending = wrapper.vm.refreshSourceComparison()
    await vi.advanceTimersByTimeAsync(9000)
    expect(monitorApi.getSourceHealth).toHaveBeenCalledTimes(calls + 1)
    resolveHealth({ status: 'DEGRADED', selectedSourceConnectivity: { okx: { connected: false } } })
    await pending
    expect(wrapper.vm.sourceHealth.status).toBe('DEGRADED')
    await wrapper.vm.refreshSourceComparison()
    expect(wrapper.vm.sourceHealth.status).toBe('HEALTHY')
    wrapper.unmount()
  })
  it('价格请求失败状态传到比较卡，并可通过刷新恢复', async () => {
    const { wrapper } = await mountMarket()
    marketApi.getMarketPrice.mockRejectedValueOnce(new Error('price unavailable'))
    await wrapper.vm.refreshSourceComparison()
    await nextTick()
    const card = wrapper.findComponent({ name: 'MarketSourceCompareCard' })
    expect(card.props('dataState')).toMatchObject({ state: 'error', retryable: true })
    expect(card.props('rows')).toEqual([])
    await card.vm.$emit('refresh')
    await flushPromises()
    expect(card.props('dataState').state).toBe('success')
    expect(card.props('rows').length).toBeGreaterThan(0)
    wrapper.unmount()
  })
  it('健康轮询发现来源断开时保留观察范围，不自动隐藏失败来源', async () => {
    const { wrapper } = await mountMarket()
    monitorApi.getSourceHealth.mockResolvedValue({
      status: 'DEGRADED',
      connectedSources: ['okx'],
      selectedSourceConnectivity: {
        okx: { connected: true },
        binance: { connected: false },
        bybit: { connected: false }
      }
    })
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(wrapper.vm.selectedSources).toEqual(['okx', 'binance', 'bybit'])
    expect(wrapper.vm.sourceHealth.connectivity.binance.connected).toBe(false)
    wrapper.unmount()
  })
  it('顶栏刷新同时获取行情、比较和健康，卸载时撤销入口', async () => {
    const pageRefresh = ref(null)
    const { wrapper } = await mountMarket({ pageRefresh })
    const healthCalls = monitorApi.getSourceHealth.mock.calls.length
    const priceCalls = marketApi.getMarketPrice.mock.calls.length
    const listCalls = marketApi.getMarketList.mock.calls.length
    await pageRefresh.value()
    expect(monitorApi.getSourceHealth.mock.calls.length).toBeGreaterThan(healthCalls)
    expect(marketApi.getMarketPrice.mock.calls.length).toBeGreaterThan(priceCalls)
    expect(marketApi.getMarketList.mock.calls.length).toBeGreaterThan(listCalls)
    wrapper.unmount()
    expect(pageRefresh.value).toBeNull()
  })
  it('周期和手动刷新更新健康状态，失败未知且恢复后清除错误', async () => {
    const { wrapper } = await mountMarket()
    monitorApi.getSourceHealth.mockRejectedValueOnce(new Error('offline'))
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(wrapper.vm.sourceHealth.status).toBe('UNKNOWN')
    expect(wrapper.vm.sourceHealth.connectivity).toEqual({})
    expect(wrapper.vm.sourceHealth.error).toContain('获取失败')
    expect(monitorApi.getSourceHealth).toHaveBeenLastCalledWith(['okx', 'binance', 'bybit'], {
      errorFeedback: 'inline'
    })
    await wrapper.findComponent({ name: 'MarketSourceCompareCard' }).vm.$emit('refresh')
    await flushPromises()
    expect(wrapper.vm.sourceHealth.status).toBe('HEALTHY')
    expect(wrapper.vm.sourceHealth.error).toBe('')
    const calls = monitorApi.getSourceHealth.mock.calls.length
    wrapper.unmount()
    await vi.advanceTimersByTimeAsync(15000)
    expect(monitorApi.getSourceHealth).toHaveBeenCalledTimes(calls)
  })

  it('卸载后迟到的健康响应不修改状态', async () => {
    const { wrapper } = await mountMarket()
    let resolveHealth
    monitorApi.getSourceHealth.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveHealth = resolve
        })
    )
    const pending = wrapper.vm.refreshSourceComparison()
    const health = wrapper.vm.sourceHealth
    wrapper.unmount()
    resolveHealth({ status: 'DEGRADED', selectedSourceConnectivity: {} })
    await pending
    expect(health.status).toBe('HEALTHY')
  })
  it('clears old candles during a new request and ignores its completion after unmount', async () => {
    const { wrapper } = await mountMarket()
    let resolve
    marketApi.getMarketKline.mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done
        })
    )
    const pending = wrapper.vm.fetchKlineData()
    expect(wrapper.vm.klineChartOption.series[0].data).toEqual([])
    expect(wrapper.vm.klineChartOption.series[0].markPoint.data).toEqual([])
    const option = wrapper.vm.klineChartOption
    wrapper.unmount()
    resolve({
      data: [{ openTime: '2026-09-19 10:00:00', open: 1, close: 2, low: 1, high: 2, volume: 3 }]
    })
    await pending
    expect(option.series[0].data).toEqual([])
  })
  it('loads the requested historical window, reports gaps, and returns to latest', async () => {
    const timestamp = Date.parse('2026-09-18T10:00:30Z')
    routeState.query = { symbol: 'ETH-USDT', at: String(timestamp), evidenceNodeId: 'case-1' }
    marketApi.getKlineData.mockResolvedValue({
      status: 'OK',
      data: [
        { openTime: '2026-09-18 10:00:00', open: 100, close: 101, low: 99, high: 102, volume: 3 }
      ]
    })
    const { wrapper } = await mountMarket()
    expect(marketApi.getKlineData).toHaveBeenCalledWith(
      'ETH-USDT',
      '1h',
      expect.objectContaining({
        startTime: '2026-09-16T08:00:00.000Z',
        endTime: '2026-09-20T12:00:00.000Z'
      })
    )
    expect(wrapper.vm.klineFocusStatus).toContain('已定位')
    marketApi.getKlineData.mockResolvedValue({ status: 'EMPTY', data: [] })
    await wrapper.vm.fetchKlineData()
    expect(wrapper.vm.klineFocusStatus).toContain('暂无数据')
    wrapper.vm.returnToLatest()
    await flushPromises()
    expect(wrapper.vm.historicalAt).toBeNull()
    expect(replaceRoute).toHaveBeenCalledWith({ query: { symbol: 'ETH-USDT' } })
    expect(marketApi.getMarketKline).toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each([401, 403])('does not apply preference writes rejected with %s', async (status) => {
    const { wrapper } = await mountMarket({ websocketOnline: true })
    wrapper.vm.openPreferenceDialog()
    const originalSymbol = wrapper.vm.currentSymbol
    const subscriptions = websocketApi.subscribeToPriceUpdate.mock.results.map(({ value }) => value)
    wrapper.vm.editingSelectedSymbols = ['ETH-USDT']
    preferenceApi.updateUserSymbolPreferences.mockRejectedValueOnce(
      Object.assign(new Error('denied'), { status })
    )
    ElMessage.success.mockClear()
    await wrapper.vm.savePreferenceSymbols()
    expect(wrapper.vm.currentSymbol).toBe(originalSymbol)
    expect(wrapper.vm.preferenceDialogVisible).toBe(true)
    expect(wrapper.vm.preferenceSaving).toBe(false)
    expect(ElMessage.success).not.toHaveBeenCalled()
    for (const subscription of subscriptions)
      expect(subscription.unsubscribe).not.toHaveBeenCalled()
    wrapper.unmount()
  })
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
    routeState.query = {}
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('distinguishes filtered empty results, failed refreshes and recovery', async () => {
    const { wrapper } = await mountMarket()
    const grid = () => wrapper.findComponent({ name: 'MarketTickerGrid' }).props('dataState')
    expect(grid().state).toBe('success')
    expect(marketApi.getMarketList).toHaveBeenCalledWith(undefined, { errorFeedback: 'inline' })
    wrapper.vm.searchKeyword = 'NO-MATCH'
    await nextTick()
    expect(grid().state).toBe('empty')
    wrapper.vm.searchKeyword = ''
    marketApi.getMarketList.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.refreshData()
    await nextTick()
    expect(grid()).toMatchObject({ state: 'degraded', retryable: true })
    expect(grid().data).toHaveLength(2)
    await wrapper.vm.refreshData()
    await nextTick()
    expect(grid()).toMatchObject({ state: 'success', errorCode: null })
    wrapper.unmount()
  })

  it.each([401, 403])('hides list data for HTTP %s without offering retry', async (status) => {
    const { wrapper } = await mountMarket()
    marketApi.getMarketList.mockRejectedValueOnce({ message: 'denied', response: { status } })
    await wrapper.vm.refreshData()
    await nextTick()
    expect(wrapper.findComponent({ name: 'MarketTickerGrid' }).props('dataState')).toMatchObject({
      state: 'permission-denied',
      data: null,
      retryable: false
    })
    wrapper.unmount()
  })

  it('does not treat an invalid response as a successful empty list', async () => {
    const { wrapper } = await mountMarket()
    marketApi.getMarketList.mockResolvedValueOnce([])
    await wrapper.vm.refreshData()
    expect(wrapper.vm.marketDataState.state).toBe('empty')
    marketApi.getMarketList.mockResolvedValueOnce({ unexpected: [] })
    await wrapper.vm.refreshData()
    expect(wrapper.vm.marketDataState.state).toBe('error')
    wrapper.unmount()
  })

  it('should prefer low-frequency sync when websocket price subscriptions are active', async () => {
    const { wrapper } = await mountMarket({
      websocketOnline: true,
      subscribeReturn: true
    })

    expect(wrapper.text()).not.toContain('下次同步')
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

    await vi.advanceTimersByTimeAsync(5_000)
    await flushPromises()

    expect(marketApi.getMarketList).toHaveBeenCalledTimes(2)
    expect(websocketApi.subscribeToPriceUpdate).toHaveBeenCalledTimes(2)
    expect(websocketApi.unsubscribeFromPriceUpdate).not.toHaveBeenCalled()
  })

  it('should keep candlesticks and volume on the same up/down color semantics', async () => {
    const { wrapper } = await mountMarket()
    const [candlestickSeries, volumeSeries] = wrapper.vm.klineChartOption.series

    expect(candlestickSeries.itemStyle).toEqual({
      color: 'theme-up',
      color0: 'theme-down',
      borderColor: 'theme-up',
      borderColor0: 'theme-down'
    })
    expect(volumeSeries.data[0].itemStyle.color).toBe('theme-up')
  })

  it('does not count flat or unavailable changes as rising markets', async () => {
    const { wrapper } = await mountMarket()
    marketApi.getMarketList.mockResolvedValue([
      { symbol: 'BTC-USDT', lastPrice: 100, change24h: 0 },
      { symbol: 'ETH-USDT', lastPrice: 200, change24h: null }
    ])

    await wrapper.vm.refreshData({ silent: true })
    await flushPromises()

    const summary = wrapper.findComponent({ name: 'MarketSummaryStrip' })
    expect(summary.props('upCount')).toBe(0)
    expect(summary.props('downCount')).toBe(0)
    wrapper.unmount()
  })

  it('derives source spread from the same price snapshot without a second quote request', async () => {
    const { wrapper } = await mountMarket()
    marketApi.getMarketPrice.mockResolvedValue({
      price: 105,
      sourcePrices: { okx: 100, binance: 110 },
      timestamp: '2026-04-17T00:00:00Z'
    })
    await wrapper.vm.refreshSourceComparison()
    expect(wrapper.vm.compareStats.spread).toBe(10)
    expect(wrapper.vm.compareStats.spreadPercent).toBe(10)
    expect(marketApi.getMarketSpread).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('preserves trust metadata and missing values across compare refreshes', async () => {
    const { wrapper } = await mountMarket()
    const rollingTrust = { status: 'STALE', effectiveFactor: 1, evaluatedAt: 2000 }
    marketApi.getMarketPrice.mockResolvedValue({
      price: 100,
      sourcePrices: { okx: 100 },
      quoteOrigin: 'HISTORICAL_KLINE',
      sourceRollingTrust: { okx: rollingTrust }
    })
    await wrapper.vm.refreshSourceComparison()
    expect(wrapper.vm.compareStats).toMatchObject({
      quoteOrigin: 'HISTORICAL_KLINE',
      confidence: null,
      sourceCoverage: null,
      connectedSourceCount: null
    })
    expect(wrapper.vm.compareRows.find((row) => row.source === 'okx')).toMatchObject({
      weight: null,
      rollingTrust
    })
    marketApi.getMarketPrice.mockResolvedValue({
      price: 100,
      sourcePrices: { okx: 100 },
      sourceWeights: { okx: 0 },
      confidence: 0,
      sourceCoverage: 0,
      connectedSourceCount: 0
    })
    await wrapper.vm.refreshSourceComparison()
    expect(wrapper.vm.compareStats).toMatchObject({
      confidence: 0,
      sourceCoverage: 0,
      connectedSourceCount: 0
    })
    expect(wrapper.vm.compareRows.find((row) => row.source === 'okx')).toMatchObject({
      weight: 0,
      rollingTrust: undefined
    })
    wrapper.unmount()
  })

  it('should keep 3-second fallback polling when websocket subscriptions are unavailable', async () => {
    const { wrapper } = await mountMarket({
      websocketOnline: false,
      subscribeReturn: false
    })

    expect(wrapper.text()).not.toContain('下次轮询')
    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalled()

    await vi.advanceTimersByTimeAsync(3_000)
    await flushPromises()

    expect(marketApi.getMarketList).toHaveBeenCalledTimes(2)
    expect(marketApi.getMarketKline).toHaveBeenCalledTimes(1)
  })

  it('should refresh market data without tearing down live price subscriptions', async () => {
    const { wrapper } = await mountMarket({
      websocketOnline: true,
      subscribeReturn: true
    })

    expect(websocketApi.subscribeToPriceUpdate).toHaveBeenCalledTimes(2)
    expect(websocketApi.unsubscribeFromPriceUpdate).not.toHaveBeenCalled()

    await wrapper.vm.refreshData({ silent: true })
    await flushPromises()

    expect(marketApi.getMarketList).toHaveBeenCalledTimes(2)
    expect(websocketApi.subscribeToPriceUpdate).toHaveBeenCalledTimes(2)
    expect(websocketApi.unsubscribeFromPriceUpdate).not.toHaveBeenCalled()
  })

  it('should save symbol preferences and resync live subscriptions', async () => {
    const { wrapper } = await mountMarket({
      websocketOnline: true,
      subscribeReturn: true
    })

    const btcSubscription = websocketApi.subscribeToPriceUpdate.mock.results[0].value
    websocketApi.subscribeToPriceUpdate.mockClear()
    websocketApi.unsubscribeFromPriceUpdate.mockClear()
    wrapper.vm.editingSelectedSymbols = ['ETH-USDT']

    await wrapper.vm.savePreferenceSymbols()
    await flushPromises()

    expect(preferenceApi.updateUserSymbolPreferences).toHaveBeenCalledWith(['ETH-USDT'])
    expect(btcSubscription.unsubscribe).toHaveBeenCalledTimes(1)
    expect(websocketApi.unsubscribeFromPriceUpdate).not.toHaveBeenCalled()
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalledWith(
      'BTC-USDT',
      expect.any(Function)
    )
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalled()
  })
})
