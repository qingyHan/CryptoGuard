import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick } from 'vue'
import Market from '@/features/market/MarketWorkspace.vue'
import { useMarketStore } from '@/stores'

const marketApi = vi.hoisted(() => ({
  getMarketList: vi.fn(),
  getMarketKline: vi.fn(),
  getMarketPrice: vi.fn(),
  getMarketSpread: vi.fn()
}))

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
  useRoute: () => ({ query: {} })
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
    props: ['items'],
    template: '<section>ticker-grid {{ items.length }}</section>'
  },
  MarketKlineChart: {
    name: 'MarketKlineChart',
    props: ['symbol', 'interval'],
    template: '<section>kline {{ symbol }} {{ interval }}</section>'
  },
  MarketRealtimeToolbar: {
    name: 'MarketRealtimeToolbar',
    props: ['refreshPlanLabel', 'refreshCountdown'],
    template: '<section>{{ refreshPlanLabel }} {{ refreshCountdown }}</section>'
  },
  MarketSourceCompareCard: {
    name: 'MarketSourceCompareCard',
    props: ['symbol', 'symbolOptions', 'stats', 'rows'],
    template: '<section>compare {{ symbol }}</section>'
  },
  MarketSummaryStrip: {
    name: 'MarketSummaryStrip',
    props: ['marketCount', 'upCount', 'downCount', 'totalVolume'],
    template: '<section>summary {{ marketCount }}</section>'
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

async function mountMarket({ websocketOnline = false, subscribeReturn = true } = {}) {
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
      stubs
    }
  })

  await flushPromises()
  await nextTick()
  return { wrapper, marketStore }
}

describe('Market view', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('should prefer low-frequency sync when websocket price subscriptions are active', async () => {
    const { wrapper } = await mountMarket({
      websocketOnline: true,
      subscribeReturn: true
    })

    expect(wrapper.text()).toContain('下次同步')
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

    await vi.advanceTimersByTimeAsync(170_000)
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

  it('should keep 10-second fallback polling when websocket subscriptions are unavailable', async () => {
    const { wrapper } = await mountMarket({
      websocketOnline: false,
      subscribeReturn: false
    })

    expect(wrapper.text()).toContain('下次轮询')
    expect(marketApi.getMarketList).toHaveBeenCalledTimes(1)
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalled()

    await vi.advanceTimersByTimeAsync(10_000)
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

    websocketApi.subscribeToPriceUpdate.mockClear()
    websocketApi.unsubscribeFromPriceUpdate.mockClear()
    wrapper.vm.editingSelectedSymbols = ['ETH-USDT']

    await wrapper.vm.savePreferenceSymbols()
    await flushPromises()

    expect(preferenceApi.updateUserSymbolPreferences).toHaveBeenCalledWith(['ETH-USDT'])
    expect(websocketApi.unsubscribeFromPriceUpdate).toHaveBeenCalledWith('BTC-USDT')
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalledWith(
      'BTC-USDT',
      expect.any(Function)
    )
    expect(websocketApi.subscribeToPriceUpdate).not.toHaveBeenCalled()
  })
})
