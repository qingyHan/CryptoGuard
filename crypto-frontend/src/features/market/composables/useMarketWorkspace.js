import { ref, reactive, onMounted, onUnmounted, watch, computed } from 'vue'
// ECharts tree-shaken imports — only needed for klineChartOption construction
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { CandlestickChart, BarChart } from 'echarts/charts'
import {
  TitleComponent,
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent
} from 'echarts/components'

use([
  CanvasRenderer,
  CandlestickChart,
  BarChart,
  TitleComponent,
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent
])
import { ElMessage } from 'element-plus'
import { useRoute } from 'vue-router'
import { useAppStore, useMarketStore } from '@/stores'
import { getMarketList, getMarketKline, getMarketPrice, getMarketSpread } from '@/api/market'
import { getSourceHealth } from '@/api/monitor'
import { formatDateTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { devError, devLog, devWarn } from '@/utils/devLog'
import { clearPriceFlashFlags, mergeRealtimePriceUpdate } from '@/utils/marketRealtime'
import { resolveMarketRefreshPlan } from '@/utils/marketRefreshPolicy'
import {
  getConnectionStatus,
  offWebSocketEvent,
  onWebSocketEvent,
  subscribeToPriceUpdate,
  unsubscribeFromPriceUpdate
} from '@/utils/websocket'
import {
  getUserSymbolPreferences,
  updateUserSymbolPreferences,
  addCustomUserSymbolPreference,
  getUserSupportedQuoteCurrencies
} from '@/api/userPreference'
import { useKlineOverlays } from './useKlineOverlays'

export function useMarketWorkspace() {
  const appStore = useAppStore()
  const marketStore = useMarketStore()
  const route = useRoute()
  const PRICE_FLASH_RESET_MS = 1000

  const marketData = ref([])
  const fallbackSymbols = ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT']
  const userSelectedSymbols = ref([...fallbackSymbols])
  const availableSymbolOptions = ref(
    fallbackSymbols.map((symbol) => ({
      symbol,
      displayName: symbol,
      baseCurrency: '',
      quoteCurrency: ''
    }))
  )
  // Two-way bind to Pinia store for cross-view state sharing
  const currentSymbol = computed({
    get: () => marketStore.selectedSymbol,
    set: (val) => marketStore.setSelectedSymbol(val)
  })
  const klineInterval = computed({
    get: () => marketStore.klineInterval,
    set: (val) => marketStore.setKlineInterval(val)
  })
  const loading = ref(false)
  const initialLoading = ref(true)
  const loadError = ref(false)
  const autoRefresh = ref(true)
  const isLive = ref(false)
  const wsConnected = ref(getConnectionStatus())
  const wsReconnecting = computed(() => appStore.wsReconnecting)
  const lastUpdateTime = ref('')
  const refreshCountdown = ref(10)
  const searchKeyword = ref('')
  const sortBy = ref('default')
  const visibleCardCount = ref(20) // virtual windowing: initial visible limit
  const klineLoading = ref(false)
  const compareSymbol = ref(fallbackSymbols[0])
  const compareLoading = ref(false)
  const compareRows = ref([])
  const sourceOptions = ['okx', 'binance', 'bybit']
  const selectedSources = ref([...sourceOptions])
  const userTouchedSources = ref(false)
  const sourceAutoSelecting = ref(false)
  const sourceHealth = reactive({
    status: 'STARTING',
    selectedSourceCoverage: 0,
    connectedSources: [],
    connectivity: {}
  })
  const preferenceDialogVisible = ref(false)
  const preferenceSaving = ref(false)
  const editingSelectedSymbols = ref([...fallbackSymbols])
  const maxSelectable = ref(20)
  const customSymbolInput = ref('')
  const customSymbolQuote = ref('USDT')
  const customSymbolAdding = ref(false)
  const quoteCurrencyOptions = ref([{ quoteCurrency: 'USDT' }])
  const defaultQuoteCurrencies = ['USDT', 'USDC', 'BTC', 'ETH']
  const compareStats = reactive({
    fusedPrice: 0,
    spread: 0,
    spreadPercent: 0,
    confidence: 0,
    sourceCoverage: 0,
    selectedSourceCount: 0,
    connectedSourceCount: 0,
    timestamp: ''
  })
  let refreshTimer = null
  let countdownTimer = null
  let flashResetTimer = null
  let previousPrices = {}
  const subscribedSymbols = new Set()
  const realtimeSubscriptionCount = ref(0)

  const normalizeSymbol = (rawSymbol) => {
    if (!rawSymbol) return ''
    const upper = String(rawSymbol)
      .trim()
      .toUpperCase()
      .replace('_', '-')
      .replace('/', '-')
      .replace(/\s+/g, '')
    if (upper.includes('-')) return upper
    const preferredQuote = String(customSymbolQuote.value || '')
      .toUpperCase()
      .trim()
    if (preferredQuote && upper.endsWith(preferredQuote) && upper.length > preferredQuote.length) {
      return `${upper.slice(0, -preferredQuote.length)}-${preferredQuote}`
    }
    const knownQuotes = Array.from(
      new Set([
        ...quoteCurrencyOptions.value
          .map((item) =>
            String(item?.quoteCurrency || '')
              .toUpperCase()
              .trim()
          )
          .filter(Boolean),
        ...defaultQuoteCurrencies
      ])
    ).sort((a, b) => b.length - a.length)
    for (const quote of knownQuotes) {
      if (upper.endsWith(quote) && upper.length > quote.length) {
        return `${upper.slice(0, -quote.length)}-${quote}`
      }
    }
    if (upper.endsWith('USDT')) return upper.replace('USDT', '-USDT')
    return upper
  }

  // 计算属性
  const upCount = computed(
    () => marketData.value.filter((item) => (item.change24h || 0) >= 0).length
  )
  const downCount = computed(
    () => marketData.value.filter((item) => (item.change24h || 0) < 0).length
  )
  const totalVolume = computed(() =>
    marketData.value.reduce((sum, item) => sum + (item.volume24h || 0), 0)
  )

  const filteredMarketData = computed(() => {
    let result = [...marketData.value]

    // 搜索过滤
    if (searchKeyword.value) {
      const keyword = searchKeyword.value.toUpperCase()
      result = result.filter((item) => item.symbol.includes(keyword))
    }

    // 排序
    switch (sortBy.value) {
      case 'price-asc':
        result.sort((a, b) => (a.lastPrice || 0) - (b.lastPrice || 0))
        break
      case 'price-desc':
        result.sort((a, b) => (b.lastPrice || 0) - (a.lastPrice || 0))
        break
      case 'change-desc':
        result.sort((a, b) => (b.change24h || 0) - (a.change24h || 0))
        break
      case 'change-asc':
        result.sort((a, b) => (a.change24h || 0) - (b.change24h || 0))
        break
    }

    return result
  })

  // Virtual windowing: only render first N cards, reveal more on demand
  const showMoreCards = () => {
    visibleCardCount.value += 20
  }

  const compareSymbolOptions = computed(() => {
    const symbols = marketData.value.map((item) => item.symbol).filter(Boolean)
    return symbols.length > 0 ? symbols : userSelectedSymbols.value
  })

  const compareDisplayTimestamp = computed(() =>
    formatDateTime(compareStats.timestamp, { showDate: true, showSeconds: true })
  )

  const normalizedSelectedSources = computed(() => {
    const selected = Array.from(
      new Set(
        selectedSources.value
          .map((source) => String(source || '').toLowerCase())
          .filter((source) => sourceOptions.includes(source))
      )
    )
    return selected.length > 0 ? selected : [...sourceOptions]
  })

  const refreshPlan = computed(() =>
    resolveMarketRefreshPlan({
      websocketConnected: wsConnected.value,
      subscribedSymbolsCount: realtimeSubscriptionCount.value
    })
  )

  const klineChartOption = ref({
    title: {
      text: 'K线图',
      left: 'center'
    },
    tooltip: {
      trigger: 'axis',
      axisPointer: {
        type: 'cross'
      },
      backgroundColor: 'rgba(50, 50, 50, 0.9)',
      textStyle: { color: '#fff' },
      formatter: function (params) {
        let result = '<strong>' + params[0].axisValue + '</strong><br/>'
        params.forEach((param) => {
          if (param.seriesName === 'K线' && param.data) {
            // 格式化价格函数：根据价格大小决定小数位数（仅 tooltip 使用）
            const fmtPrice = (price) => {
              if (price === null || price === undefined || isNaN(price)) return '-'
              const num = parseFloat(price)
              if (num >= 10000)
                return num.toLocaleString('en-US', {
                  minimumFractionDigits: 1,
                  maximumFractionDigits: 1
                })
              if (num >= 100)
                return num.toLocaleString('en-US', {
                  minimumFractionDigits: 2,
                  maximumFractionDigits: 2
                })
              if (num >= 1)
                return num.toLocaleString('en-US', {
                  minimumFractionDigits: 4,
                  maximumFractionDigits: 4
                })
              return num.toLocaleString('en-US', {
                minimumFractionDigits: 6,
                maximumFractionDigits: 6
              })
            }

            // ECharts candlestick tooltip的param.data格式: [index, open, close, low, high]
            // 第一个元素是数据索引，需要跳过
            const data = param.data
            const open = data[1]
            const close = data[2]
            const low = data[3]
            const high = data[4]
            result += `开: $${fmtPrice(open)}<br/>`
            result += `收: $${fmtPrice(close)}<br/>`
            result += `低: $${fmtPrice(low)}<br/>`
            result += `高: $${fmtPrice(high)}<br/>`
          } else if (param.seriesName === '成交量') {
            const vol = param.data?.value || param.data || 0
            // 格式化成交量，添加单位说明
            let volStr
            if (vol >= 1e9) {
              volStr = (vol / 1e9).toFixed(2) + ' B' // 十亿
            } else if (vol >= 1e6) {
              volStr = (vol / 1e6).toFixed(2) + ' M' // 百万
            } else if (vol >= 1e3) {
              volStr = (vol / 1e3).toFixed(2) + ' K' // 千
            } else {
              volStr = vol.toFixed(4) // 小数保留4位（加密货币交易量通常较小）
            }
            result += `成交量: ${volStr} 个<br/>`
          }
        })
        return result
      }
    },
    legend: {
      data: ['K线', '成交量'],
      top: 30
    },
    grid: [
      {
        left: '10%',
        right: '8%',
        top: '12%',
        height: '48%'
      },
      {
        left: '10%',
        right: '8%',
        top: '68%',
        height: '15%'
      }
    ],
    xAxis: [
      {
        type: 'category',
        data: [],
        scale: true,
        boundaryGap: true,
        axisLine: { onZero: false },
        splitLine: { show: false },
        axisLabel: {
          show: true, // 显示K线图的x轴标签
          fontSize: 10,
          interval: 'auto'
        }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: [],
        scale: true,
        boundaryGap: true,
        axisLine: { onZero: false },
        axisLabel: {
          show: false // 隐藏成交量图的x轴标签，避免重复
        },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        splitArea: { show: true }
      },
      {
        scale: true,
        gridIndex: 1,
        splitNumber: 3,
        name: '', // 移除成交量名称，避免与x轴重叠
        nameLocation: 'end',
        nameTextStyle: {
          color: '#666',
          fontSize: 12
        },
        axisLabel: {
          show: true,
          fontSize: 10,
          color: '#666',
          formatter: (value) => {
            if (value >= 1e9) return (value / 1e9).toFixed(1) + 'B'
            if (value >= 1e6) return (value / 1e6).toFixed(1) + 'M'
            if (value >= 1e3) return (value / 1e3).toFixed(1) + 'K'
            return value.toFixed(0)
          }
        },
        axisLine: {
          show: true,
          lineStyle: { color: '#e0e0e0' }
        },
        axisTick: {
          show: true,
          lineStyle: { color: '#e0e0e0' }
        },
        splitLine: {
          show: true,
          lineStyle: {
            type: 'dashed',
            color: '#f0f0f0'
          }
        }
      }
    ],
    dataZoom: [
      {
        type: 'inside',
        xAxisIndex: [0, 1],
        start: 60,
        end: 100
      },
      {
        show: true,
        xAxisIndex: [0, 1],
        type: 'slider',
        top: '88%',
        height: 20,
        start: 60,
        end: 100
      }
    ],
    series: [
      {
        name: 'K线',
        type: 'candlestick',
        data: [],
        itemStyle: {
          color: '#ef4444',
          color0: '#10b981',
          borderColor: '#ef4444',
          borderColor0: '#10b981'
        }
      },
      {
        name: '成交量',
        type: 'bar',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: []
      }
    ]
  })

  const updateLastUpdateTime = () => {
    lastUpdateTime.value = formatTimeOnly(new Date(), { showSeconds: true })
  }

  const getRefreshIntervalMs = () => refreshPlan.value.intervalMs

  const syncLiveState = () => {
    isLive.value = wsConnected.value && realtimeSubscriptionCount.value > 0
  }

  const scheduleFlashReset = () => {
    if (flashResetTimer) clearTimeout(flashResetTimer)
    flashResetTimer = setTimeout(() => {
      marketData.value = clearPriceFlashFlags(marketData.value)
    }, PRICE_FLASH_RESET_MS)
  }

  const startCountdown = (intervalMs = getRefreshIntervalMs()) => {
    refreshCountdown.value = Math.max(1, Math.ceil(intervalMs / 1000))
    if (countdownTimer) clearInterval(countdownTimer)
    countdownTimer = setInterval(() => {
      if (refreshCountdown.value > 0) {
        refreshCountdown.value--
      }
    }, 1000)
  }

  const toggleAutoRefresh = () => {
    autoRefresh.value = !autoRefresh.value
    if (autoRefresh.value) {
      startAutoRefresh()
    } else {
      stopAutoRefresh()
    }
  }

  const startAutoRefresh = () => {
    if (refreshTimer) clearInterval(refreshTimer)
    const plan = refreshPlan.value
    const intervalMs = plan.intervalMs
    syncLiveState()
    refreshTimer = setInterval(() => {
      refreshData({ silent: plan.mode === 'sync' })
      startCountdown(intervalMs)
    }, intervalMs)
    startCountdown(intervalMs)
  }

  const stopAutoRefresh = () => {
    if (refreshTimer) clearInterval(refreshTimer)
    if (countdownTimer) clearInterval(countdownTimer)
  }

  const unsubscribeRealtimePrices = () => {
    Array.from(subscribedSymbols).forEach((symbol) => {
      unsubscribeFromPriceUpdate(symbol)
    })
    subscribedSymbols.clear()
    realtimeSubscriptionCount.value = 0
    syncLiveState()
  }

  const handleRealtimePriceUpdate = (payload) => {
    const result = mergeRealtimePriceUpdate(marketData.value, payload, previousPrices)
    if (!result.updated) {
      return
    }

    marketData.value = result.items
    previousPrices = result.previousPrices
    updateLastUpdateTime()
    syncLiveState()

    if (compareSymbol.value === result.payload?.symbol) {
      compareStats.fusedPrice = result.payload.price
      if (result.payload.timestamp) {
        compareStats.timestamp = result.payload.timestamp
      }
    }

    scheduleFlashReset()
  }

  const syncRealtimeSubscriptions = () => {
    if (!wsConnected.value) {
      unsubscribeRealtimePrices()
      return
    }

    const nextSymbols = new Set(userSelectedSymbols.value.map(normalizeSymbol).filter(Boolean))

    Array.from(subscribedSymbols).forEach((symbol) => {
      if (!nextSymbols.has(symbol)) {
        unsubscribeFromPriceUpdate(symbol)
        subscribedSymbols.delete(symbol)
      }
    })

    nextSymbols.forEach((symbol) => {
      if (!subscribedSymbols.has(symbol)) {
        const subscription = subscribeToPriceUpdate(symbol, handleRealtimePriceUpdate)
        if (subscription) {
          subscribedSymbols.add(symbol)
        }
      }
    })

    realtimeSubscriptionCount.value = subscribedSymbols.size
    syncLiveState()
  }

  const handleWebSocketConnect = () => {
    wsConnected.value = true
    syncRealtimeSubscriptions()
    if (autoRefresh.value) {
      startAutoRefresh()
    }
  }

  const handleWebSocketDisconnect = () => {
    wsConnected.value = false
    unsubscribeRealtimePrices()
    if (autoRefresh.value) {
      startAutoRefresh()
    }
  }

  const loadUserSymbolPreferences = async () => {
    try {
      const res = await getUserSymbolPreferences()
      maxSelectable.value = Number(res?.maxSelectable || 20)
      const selected = Array.isArray(res?.selectedSymbols)
        ? res.selectedSymbols.map(normalizeSymbol).filter(Boolean)
        : []
      const available = Array.isArray(res?.availableSymbols) ? res.availableSymbols : []

      if (available.length > 0) {
        availableSymbolOptions.value = available
          .map((item) => ({
            symbol: normalizeSymbol(item.symbol),
            displayName: item.displayName || normalizeSymbol(item.symbol),
            baseCurrency: item.baseCurrency || '',
            quoteCurrency: item.quoteCurrency || ''
          }))
          .filter((item) => item.symbol)
      }

      if (selected.length > 0) {
        userSelectedSymbols.value = selected
      } else if (availableSymbolOptions.value.length > 0) {
        userSelectedSymbols.value = availableSymbolOptions.value
          .slice(0, 4)
          .map((item) => item.symbol)
      }

      if (!userSelectedSymbols.value.includes(currentSymbol.value)) {
        currentSymbol.value = userSelectedSymbols.value[0] || fallbackSymbols[0]
      }
      if (!userSelectedSymbols.value.includes(compareSymbol.value)) {
        compareSymbol.value = userSelectedSymbols.value[0] || fallbackSymbols[0]
      }
      syncRealtimeSubscriptions()
    } catch (error) {
      devWarn('加载用户交易对偏好失败，使用默认交易对:', error)
    }
  }

  const loadSupportedQuoteCurrencies = async () => {
    try {
      const res = await getUserSupportedQuoteCurrencies()
      if (Array.isArray(res) && res.length > 0) {
        quoteCurrencyOptions.value = res
        const normalizedQuote = String(customSymbolQuote.value || '').toUpperCase()
        if (!res.some((item) => String(item.quoteCurrency).toUpperCase() === normalizedQuote)) {
          customSymbolQuote.value = res[0].quoteCurrency
        }
      }
    } catch (error) {
      devWarn('加载计价货币列表失败，使用默认计价货币列表')
      quoteCurrencyOptions.value = defaultQuoteCurrencies.map((quoteCurrency) => ({
        quoteCurrency
      }))
    }
  }

  const openPreferenceDialog = () => {
    editingSelectedSymbols.value = [...userSelectedSymbols.value]
    if (!customSymbolQuote.value) {
      customSymbolQuote.value = quoteCurrencyOptions.value[0]?.quoteCurrency || 'USDT'
    }
    preferenceDialogVisible.value = true
  }

  const addCustomSymbol = async () => {
    if (!customSymbolInput.value || !customSymbolInput.value.trim()) {
      ElMessage.warning('请输入交易对')
      return
    }
    if (editingSelectedSymbols.value.length >= maxSelectable.value) {
      ElMessage.warning(`最多可选择 ${maxSelectable.value} 个交易对`)
      return
    }
    customSymbolAdding.value = true
    try {
      const result = await addCustomUserSymbolPreference(
        customSymbolInput.value.trim(),
        customSymbolQuote.value || undefined
      )
      const selected = Array.isArray(result?.selectedSymbols)
        ? result.selectedSymbols.map(normalizeSymbol).filter(Boolean)
        : []
      if (result?.maxSelectable) {
        maxSelectable.value = Number(result.maxSelectable)
      }
      const addedSymbol = normalizeSymbol(result?.addedSymbol)
      if (
        addedSymbol &&
        !availableSymbolOptions.value.some((item) => item.symbol === addedSymbol)
      ) {
        availableSymbolOptions.value = [
          ...availableSymbolOptions.value,
          {
            symbol: addedSymbol,
            displayName: addedSymbol,
            baseCurrency: addedSymbol.split('-')[0] || '',
            quoteCurrency: addedSymbol.split('-')[1] || ''
          }
        ]
      }
      if (selected.length > 0) {
        editingSelectedSymbols.value = selected
        userSelectedSymbols.value = selected
      }
      customSymbolInput.value = ''
      await loadUserSymbolPreferences()
      ElMessage.success(`已添加 ${result?.addedSymbol || '交易对'}`)
    } catch (error) {
      ElMessage.error(
        error?.response?.data?.message || '交易对校验失败，请检查输入或联系管理员开放候选池'
      )
    } finally {
      customSymbolAdding.value = false
    }
  }

  const savePreferenceSymbols = async () => {
    const normalized = Array.from(
      new Set(editingSelectedSymbols.value.map(normalizeSymbol).filter(Boolean))
    )
    if (normalized.length === 0) {
      ElMessage.warning('至少选择一个交易对')
      return
    }
    if (normalized.length > maxSelectable.value) {
      ElMessage.warning(`最多可选择 ${maxSelectable.value} 个交易对`)
      return
    }
    preferenceSaving.value = true
    try {
      await updateUserSymbolPreferences(normalized)
      userSelectedSymbols.value = normalized
      if (!userSelectedSymbols.value.includes(currentSymbol.value)) {
        currentSymbol.value = userSelectedSymbols.value[0]
      }
      if (!userSelectedSymbols.value.includes(compareSymbol.value)) {
        compareSymbol.value = userSelectedSymbols.value[0]
      }
      preferenceDialogVisible.value = false
      ElMessage.success('交易对偏好已保存')
      syncRealtimeSubscriptions()
      await refreshData()
      await fetchKlineData()
      await loadCompareData()
    } catch (error) {
      ElMessage.error(error?.response?.data?.message || '保存失败')
    } finally {
      preferenceSaving.value = false
    }
  }

  const refreshData = async ({ silent = false } = {}) => {
    if (!silent) {
      loading.value = true
    }
    loadError.value = false
    try {
      let data = []

      // 首先尝试从后端获取
      try {
        const response = await getMarketList()
        if (Array.isArray(response)) {
          data = response
        } else if (response && typeof response === 'object') {
          if (Array.isArray(response.data)) {
            data = response.data
          } else if (Array.isArray(response.records)) {
            data = response.records
          } else if (response.list && Array.isArray(response.list)) {
            data = response.list
          }
        }
      } catch (e) {
        devWarn('后端市场数据获取失败:', e.message)
      }

      // 标准化所有数据的symbol并去重
      const symbolMap = new Map()
      data.forEach((item) => {
        const normalized = normalizeSymbol(item.symbol)
        const currentPrice = parseFloat(item.price || item.lastPrice || 0)
        if (normalized && currentPrice > 0 && !symbolMap.has(normalized)) {
          symbolMap.set(normalized, { ...item, symbol: normalized })
        }
      })
      data = Array.from(symbolMap.values())

      if (data.length === 0) {
        devWarn('后端暂未返回有效市场价格')
      }

      const newData = data.map((item) => {
        const prevPrice = previousPrices[item.symbol]
        let priceDirection = null
        let priceFlash = false

        // 使用 price 或 lastPrice（取决于API返回字段）
        const currentPrice = parseFloat(item.price || item.lastPrice || 0)

        if (prevPrice !== undefined && currentPrice !== prevPrice && currentPrice > 0) {
          priceDirection = currentPrice > prevPrice ? 'up' : 'down'
          priceFlash = true
        }

        if (currentPrice > 0) {
          previousPrices[item.symbol] = currentPrice
        }

        return {
          ...item,
          lastPrice: currentPrice, // 确保使用 lastPrice 字段
          change24h: parseFloat(item.change24h || 0),
          volume24h: parseFloat(item.volume24h || item.volume || 0),
          high24h: item.high24h ? parseFloat(item.high24h) : null,
          low24h: item.low24h ? parseFloat(item.low24h) : null,
          priceDirection,
          priceFlash
        }
      })

      // 按用户配置顺序排序
      const sortOrder = userSelectedSymbols.value.reduce((acc, symbol, idx) => {
        acc[symbol] = idx + 1
        return acc
      }, {})
      newData.sort((a, b) => (sortOrder[a.symbol] || 99) - (sortOrder[b.symbol] || 99))

      marketData.value = newData
      updateLastUpdateTime()
      syncLiveState()

      scheduleFlashReset()
    } catch (error) {
      devError('Failed to fetch market data:', error)
      loadError.value = error.message || '市场数据加载失败'
      syncLiveState()
    } finally {
      if (!silent) {
        loading.value = false
      }
    }
  }

  const unwrapApiData = (response) =>
    response && response.code !== undefined && response.data !== undefined
      ? response.data
      : response

  const loadSourceHealth = async () => {
    try {
      const data = unwrapApiData(await getSourceHealth(normalizedSelectedSources.value)) || {}
      const connected = Array.isArray(data.connectedSources)
        ? data.connectedSources.map((source) => String(source).toLowerCase())
        : []
      sourceHealth.status = data.status || 'STARTING'
      sourceHealth.selectedSourceCoverage = Number(
        data.selectedSourceCoverage ?? data.sourceCoverage ?? 0
      )
      sourceHealth.connectedSources = connected
      sourceHealth.connectivity = data.selectedSourceConnectivity || {}
      if (!userTouchedSources.value && connected.length > 0) {
        sourceAutoSelecting.value = true
        selectedSources.value = connected.filter((source) => sourceOptions.includes(source))
        setTimeout(() => {
          sourceAutoSelecting.value = false
        }, 0)
      }
    } catch (error) {
      devWarn('多源连通性获取失败:', error)
      sourceHealth.status = 'UNKNOWN'
      sourceHealth.selectedSourceCoverage = 0
      sourceHealth.connectedSources = []
      sourceHealth.connectivity = {}
    }
  }

  const loadCompareData = async () => {
    compareLoading.value = true
    try {
      const symbol = compareSymbol.value
      const sources = normalizedSelectedSources.value
      const [fusedResp, spreadResp] = await Promise.all([
        getMarketPrice(symbol, 'fused', sources),
        getMarketSpread(symbol, sources)
      ])
      const fusedData = unwrapApiData(fusedResp) || {}
      const spreadData = unwrapApiData(spreadResp) || {}

      const fusedPrice = Number(fusedData?.price || 0)
      const sourcePrices = fusedData?.sourcePrices || spreadData?.sourcePrices || {}
      const sourceWeights = fusedData?.sourceWeights || {}
      const confidence = Number(fusedData?.confidence || 0)
      const spread = Number(spreadData?.spread || 0)
      const spreadPercent = Number(spreadData?.spreadPercent || 0)

      compareStats.fusedPrice = fusedPrice > 0 ? fusedPrice : null
      compareStats.spread = spread
      compareStats.spreadPercent = spreadPercent
      compareStats.confidence = confidence
      compareStats.timestamp = fusedData?.timestamp || spreadData?.timestamp || ''
      compareStats.sourceCoverage = Number(
        fusedData?.sourceCoverage ?? spreadData?.sourceCoverage ?? 0
      )
      compareStats.selectedSourceCount = Number(
        fusedData?.selectedSourceCount ?? spreadData?.selectedSourceCount ?? sources.length
      )
      compareStats.connectedSourceCount = Number(
        fusedData?.connectedSourceCount ?? spreadData?.connectedSourceCount ?? 0
      )

      compareRows.value = sources.map((source) => {
        const price = Number(sourcePrices?.[source] || 0)
        const weight = Number(sourceWeights?.[source] || 0)
        const available = price > 0
        const healthDetail = sourceHealth.connectivity?.[source] || {}
        const diff = fusedPrice > 0 && available ? price - fusedPrice : null
        const diffPct = fusedPrice > 0 && available ? (diff / fusedPrice) * 100 : null
        return {
          source,
          sourceLabel: source.toUpperCase(),
          price: available ? price : null,
          weight: Number.isFinite(weight) ? weight : null,
          diff,
          diffPct,
          available,
          connected: Boolean(
            healthDetail.connected ?? sourceHealth.connectedSources.includes(source)
          ),
          activeSymbols: Number(healthDetail.activeSymbols || 0),
          stale: Boolean(healthDetail.stale),
          lastSeenAgeMs: Number(healthDetail.lastSeenAgeMs ?? -1)
        }
      })
    } catch (error) {
      devWarn('多源对比数据获取失败:', error)
      compareStats.fusedPrice = null
      compareStats.spread = null
      compareStats.spreadPercent = null
      compareStats.confidence = null
      compareStats.timestamp = ''
      compareStats.sourceCoverage = null
      compareStats.selectedSourceCount = 0
      compareStats.connectedSourceCount = 0
      compareRows.value = []
    } finally {
      compareLoading.value = false
    }
  }

  const fetchKlineData = async () => {
    klineLoading.value = true
    try {
      let klineList = []

      // 首先尝试从后端获取
      // 注意：后端 /api/market/kline 返回结构是 ApiResponse<Map>，data 字段是
      //   { symbol, interval, source, count, data: [<klines>] }
      // request.js 拦截器已剥到 ApiResponse 一层，所以这里 response.data 是上面的 Map，
      // 真正的 K线数组在 response.data.data。下面统一兜底 3 种历史形态：
      //   ① response.data.data        ← 当前统一 API 正解
      //   ② response.data 是 array    ← 旧版/某些 v1 接口
      //   ③ response 本身是 array     ← 极端兼容情况
      try {
        const response = await getMarketKline(
          currentSymbol.value,
          klineInterval.value,
          'fused',
          100
        )
        const inner = response?.data
        if (inner && Array.isArray(inner.data)) {
          klineList = inner.data
        } else if (Array.isArray(inner)) {
          klineList = inner
        } else if (Array.isArray(response)) {
          klineList = response
        }
      } catch (e) {
        devWarn('后端K线数据获取失败:', e.message)
      }

      if (klineList.length === 0) {
        devWarn(`${currentSymbol.value} 后端暂无K线数据`)
      }

      devLog(
        `K线数据获取: ${currentSymbol.value}, 周期: ${klineInterval.value}, 数据量: ${klineList.length}`
      )

      if (klineList && klineList.length > 0) {
        // 按时间升序排列
        const sortedData = [...klineList].sort((a, b) => {
          const timeA = parseDateTime(a.openTime)?.getTime() || 0
          const timeB = parseDateTime(b.openTime)?.getTime() || 0
          return timeA - timeB
        })

        const times = sortedData.map((item) => {
          const localDate = parseDateTime(item.openTime)
          if (!localDate) return ''

          // 根据时间周期选择显示格式（使用本地时间）
          if (klineInterval.value === '1d') {
            return localDate.toLocaleDateString('zh-CN', { month: '2-digit', day: '2-digit' })
          } else if (klineInterval.value === '1h' || klineInterval.value === '4h') {
            return formatDateTime(localDate, { showDate: true, showSeconds: false })
          } else {
            return formatTimeOnly(localDate, { showSeconds: false })
          }
        })

        // K 线数据格式: [open, close, low, high]
        const candlestickData = sortedData.map((item) => [
          parseFloat(item.open),
          parseFloat(item.close),
          parseFloat(item.low),
          parseFloat(item.high)
        ])

        // 成交量数据，根据涨跌设置颜色
        const volumeData = sortedData.map((item) => ({
          value: parseFloat(item.volume),
          itemStyle: {
            color: parseFloat(item.close) >= parseFloat(item.open) ? '#10b981' : '#ef4444'
          }
        }))

        klineChartOption.value.xAxis[0].data = times
        klineChartOption.value.xAxis[1].data = times
        klineChartOption.value.series[0].data = candlestickData
        klineChartOption.value.series[1].data = volumeData
        klineChartOption.value.title.text = `${currentSymbol.value} K线图`

        // [F-K1] 同步快照供 overlay 使用，并重新计算 markPoint/markLine
        klineSnapshot.value = {
          times,
          openTimes: sortedData.map((item) => parseDateTime(item.openTime)?.getTime() || 0),
          candlesticks: candlestickData
        }
        klineOverlays.applyAndForward()

        devLog(`K线图更新成功: ${candlestickData.length}根K线`)
      } else {
        devWarn(`${currentSymbol.value} 暂无K线数据，等待Flink作业生成数据...`)
        // 显示空状态提示
        klineChartOption.value.xAxis[0].data = []
        klineChartOption.value.xAxis[1].data = []
        klineChartOption.value.series[0].data = []
        klineChartOption.value.series[1].data = []
        klineChartOption.value.title.text = `${currentSymbol.value} K线图 (等待数据中...)`
        klineSnapshot.value = { times: [], openTimes: [], candlesticks: [] }
        klineOverlays.applyAndForward()
      }
    } catch (error) {
      devError('Failed to fetch kline data:', error)
      // 显示错误状态
      klineChartOption.value.xAxis[0].data = []
      klineChartOption.value.xAxis[1].data = []
      klineChartOption.value.series[0].data = []
      klineChartOption.value.series[1].data = []
      klineChartOption.value.title.text = `${currentSymbol.value} K线图 (加载失败)`
      klineSnapshot.value = { times: [], openTimes: [], candlesticks: [] }
      klineOverlays.applyAndForward()
    } finally {
      klineLoading.value = false
    }
  }

  const viewDetail = (symbol) => {
    currentSymbol.value = symbol
  }

  // [F-K1] K线信号 / 支撑压力位叠加
  // 维护当前 K 线的"原始"快照，供 overlay 计算坐标使用
  const klineSnapshot = ref({ times: [], openTimes: [], candlesticks: [] })

  const klineOverlays = useKlineOverlays({
    symbol: currentSymbol,
    timeframe: klineInterval,
    getKlineSnapshot: () => klineSnapshot.value,
    applyOverlays: (overlay) => {
      // 把 overlay 注入 candlestick series 的 markPoint / markLine
      const series = klineChartOption.value?.series
      if (!Array.isArray(series) || series.length === 0) return
      const candlestickSeries = series[0]
      if (!candlestickSeries) return
      candlestickSeries.markPoint = overlay.markPoint
      candlestickSeries.markLine = overlay.markLine
      // 触发 vue-echarts 重新渲染（直接替换 series 数组引用）
      klineChartOption.value = {
        ...klineChartOption.value,
        series: [...series]
      }
    }
  })

  watch([currentSymbol, klineInterval], () => {
    fetchKlineData()
    // [F-K1] 切换 symbol/周期时也重新拉信号 + 支撑压力位
    klineOverlays.fetchOverlays()
  })

  watch(compareSymbol, () => {
    loadCompareData()
  })

  watch(
    () => selectedSources.value.join(','),
    async () => {
      if (!sourceAutoSelecting.value) {
        userTouchedSources.value = true
      }
      await loadSourceHealth()
      await loadCompareData()
    }
  )

  // [H-W10] 只监听数组身份变化（add/remove/replace），避免对每个元素属性都做深度 diff
  watch(
    () => userSelectedSymbols.value && userSelectedSymbols.value.length,
    () => {
      syncRealtimeSubscriptions()
      if (autoRefresh.value) {
        startAutoRefresh()
      }
    }
  )

  // [P1-6] 从告警跳转：?symbol=&at=&alertId= → 预选交易对并提示告警时刻。
  // 必须在 loadUserSymbolPreferences() 之后调用——后者会把不在自选列表里的当前symbol重置掉。
  const applyRouteFocus = () => {
    const qSymbol = normalizeSymbol(route?.query?.symbol)
    if (qSymbol) {
      // 确保告警交易对在自选列表中，避免被偏好加载逻辑重置
      if (!userSelectedSymbols.value.includes(qSymbol)) {
        userSelectedSymbols.value = [qSymbol, ...userSelectedSymbols.value]
      }
      currentSymbol.value = qSymbol
    }
    const rawAt = route?.query?.at
    if (rawAt) {
      const ts = Number(rawAt)
      if (!Number.isNaN(ts) && ts > 0) {
        ElMessage.info(
          `已定位 ${qSymbol || currentSymbol.value} 在 ${formatDateTime(new Date(ts), { showDate: true, showSeconds: true })} 的告警时刻`
        )
      }
    }
  }

  onMounted(async () => {
    try {
      onWebSocketEvent('connect', handleWebSocketConnect)
      onWebSocketEvent('disconnect', handleWebSocketDisconnect)
      wsConnected.value = getConnectionStatus()
      await Promise.all([loadUserSymbolPreferences(), loadSupportedQuoteCurrencies()])
      applyRouteFocus()
      await loadSourceHealth()
      await refreshData()
      fetchKlineData()
      loadCompareData()
      // [F-K1] 初始挂载时同步拉一次 overlay 数据
      klineOverlays.fetchOverlays()
      syncRealtimeSubscriptions()
      startAutoRefresh()
    } catch (e) {
      devError('Market initial load failed:', e)
      loadError.value = e.message || '市场数据加载失败'
    } finally {
      initialLoading.value = false
    }
  })

  onUnmounted(() => {
    offWebSocketEvent('connect', handleWebSocketConnect)
    offWebSocketEvent('disconnect', handleWebSocketDisconnect)
    unsubscribeRealtimePrices()
    stopAutoRefresh()
    if (flashResetTimer) clearTimeout(flashResetTimer)
  })

  return {
    isLive,
    wsConnected,
    wsReconnecting,
    lastUpdateTime,
    refreshPlan,
    refreshCountdown,
    autoRefresh,
    loading,
    toggleAutoRefresh,
    refreshData,
    marketData,
    upCount,
    downCount,
    totalVolume,
    compareSymbol,
    selectedSources,
    sourceOptions,
    sourceHealth,
    compareSymbolOptions,
    compareLoading,
    compareStats,
    compareRows,
    compareDisplayTimestamp,
    loadCompareData,
    searchKeyword,
    sortBy,
    openPreferenceDialog,
    filteredMarketData,
    initialLoading,
    loadError,
    visibleCardCount,
    showMoreCards,
    viewDetail,
    currentSymbol,
    klineInterval,
    klineLoading,
    klineChartOption,
    preferenceDialogVisible,
    maxSelectable,
    customSymbolQuote,
    quoteCurrencyOptions,
    customSymbolInput,
    customSymbolAdding,
    addCustomSymbol,
    editingSelectedSymbols,
    availableSymbolOptions,
    preferenceSaving,
    savePreferenceSymbols,
    // [F-K1] K线信号叠加状态与切换
    klineShowSignals: klineOverlays.showSignals,
    klineShowLevels: klineOverlays.showLevels,
    klineSignalCount: klineOverlays.signalCount,
    klineHasLevels: klineOverlays.hasLevels
  }
}
