import { ref, reactive, inject, onMounted, onUnmounted, watch, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import { useAppStore, useMarketStore } from '@/stores'
import {
  getFundingRateHistory,
  getKlineData,
  getMarketList,
  getMarketKline,
  getMarketPrice
} from '@/api/market'
import { focusedCandleIndex, klineFocusWindow } from './klineFocus'
import { getSourceHealth } from '@/api/monitor'
import { formatDateTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { parseFiniteNumber } from '@/utils/formatters'
import { devError, devLog, devWarn } from '@/utils/devLog'
import { clearPriceFlashFlags, mergeRealtimePriceUpdate } from '@/utils/marketRealtime'
import { resolveMarketRefreshPlan } from '@/utils/marketRefreshPolicy'
import { createDataState, DATA_STATES } from '@/utils/dataState'
import {
  getConnectionStatus,
  offWebSocketEvent,
  onWebSocketEvent,
  subscribeToPriceUpdate
} from '@/utils/websocket'
import {
  getUserSymbolPreferences,
  updateUserSymbolPreferences,
  addCustomUserSymbolPreference,
  getUserSupportedQuoteCurrencies
} from '@/api/userPreference'
import { useKlineOverlays } from './useKlineOverlays'
import { createKlineChartOption } from './klineChartOption'

export function createLatestRequestGate() {
  let generation = 0
  return {
    begin: () => ++generation,
    isCurrent: (requestGeneration) => requestGeneration === generation,
    invalidate: () => ++generation
  }
}

export function useMarketWorkspace() {
  const appStore = useAppStore()
  const marketStore = useMarketStore()
  const route = useRoute()
  const router = useRouter()
  const klineRequestGate = createLatestRequestGate()
  const historicalAt = ref(null)
  const klineFocusStatus = ref('')
  const returnToLatest = () => {
    historicalAt.value = null
    const query = { ...route.query }
    for (const key of ['at', 'alertId', 'evidenceNodeId', 'evidenceNodeType']) delete query[key]
    router.replace({ query })
  }
  const pageRefresh = inject('pageRefresh', null)
  let disposed = false
  const { resolvedTheme } = useTheme()
  const PRICE_FLASH_RESET_MS = 1000
  const currentChartColors = () => readChartTokens(resolvedTheme.value)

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
  const marketErrorStatus = ref(null)
  const marketDataState = computed(() => {
    const denied = [401, 403].includes(marketErrorStatus.value)
    const hasData = marketData.value.length > 0
    return createDataState({
      state: denied
        ? DATA_STATES.PERMISSION_DENIED
        : initialLoading.value || loading.value
          ? DATA_STATES.LOADING
          : loadError.value
            ? hasData
              ? DATA_STATES.DEGRADED
              : DATA_STATES.ERROR
            : filteredMarketData.value.length
              ? DATA_STATES.SUCCESS
              : DATA_STATES.EMPTY,
      data: denied ? null : filteredMarketData.value,
      errorCode: loadError.value ? 'market_list_unavailable' : null,
      retryable:
        Boolean(loadError.value) &&
        !denied &&
        (marketErrorStatus.value == null ||
          [408, 429].includes(marketErrorStatus.value) ||
          marketErrorStatus.value >= 500)
    })
  })
  const isLive = ref(false)
  const wsConnected = ref(getConnectionStatus())
  const wsReconnecting = computed(() => appStore.wsReconnecting)
  const searchKeyword = ref('')
  const sortBy = ref('default')
  const visibleCardCount = ref(20) // virtual windowing: initial visible limit
  const klineLoading = ref(false)
  const fundingLoading = ref(false)
  const fundingLatest = ref(null)
  const fundingHistory = ref([])
  const fundingCount = ref(0)
  const fundingProvenance = ref('NO_SAMPLE')
  const fundingError = ref('')
  const fundingDataState = computed(() =>
    createDataState({
      state: fundingLoading.value
        ? DATA_STATES.LOADING
        : fundingError.value
          ? fundingHistory.value.length
            ? DATA_STATES.DEGRADED
            : DATA_STATES.ERROR
          : fundingHistory.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
      data: fundingHistory.value,
      errorCode: fundingError.value ? 'funding_history_unavailable' : null,
      retryable: Boolean(fundingError.value)
    })
  )
  const compareSymbol = ref(fallbackSymbols[0])
  const compareLoading = ref(false)
  const compareError = ref('')
  const compareDataState = computed(() =>
    createDataState({
      state: compareLoading.value
        ? compareRows.value.length
          ? DATA_STATES.STALE
          : DATA_STATES.LOADING
        : compareError.value
          ? compareRows.value.length
            ? DATA_STATES.DEGRADED
            : DATA_STATES.ERROR
          : compareRows.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
      data: compareRows.value,
      isStale: compareLoading.value && compareRows.value.length > 0,
      errorCode: compareError.value ? 'market_compare_unavailable' : null,
      retryable: Boolean(compareError.value)
    })
  )
  const compareRows = ref([])
  const sourceOptions = ['okx', 'binance', 'bybit']
  const selectedSources = ref([...sourceOptions])
  const userTouchedSources = ref(false)
  const sourceAutoSelecting = ref(false)
  const sourceHealth = reactive({
    status: 'STARTING',
    error: '',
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
    quoteOrigin: 'UNKNOWN',
    fusedPrice: null,
    spread: null,
    spreadPercent: null,
    confidence: null,
    sourceCoverage: null,
    selectedSourceCount: null,
    connectedSourceCount: null,
    timestamp: ''
  })
  let refreshTimer = null
  let flashResetTimer = null
  let previousPrices = {}
  const fundingRequestGate = createLatestRequestGate()
  const marketRequestGate = createLatestRequestGate()
  let refreshInFlight = null
  const subscribedSymbols = new Map()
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
    () =>
      marketData.value.filter((item) => Number.isFinite(item.change24h) && item.change24h > 0)
        .length
  )
  const downCount = computed(
    () =>
      marketData.value.filter((item) => Number.isFinite(item.change24h) && item.change24h < 0)
        .length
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

  const klineChartOption = ref(createKlineChartOption(currentChartColors()))

  const syncLiveState = () => {
    isLive.value = wsConnected.value && realtimeSubscriptionCount.value > 0
  }

  const scheduleFlashReset = () => {
    if (flashResetTimer) clearTimeout(flashResetTimer)
    flashResetTimer = setTimeout(() => {
      marketData.value = clearPriceFlashFlags(marketData.value)
    }, PRICE_FLASH_RESET_MS)
  }

  const startAutoRefresh = () => {
    if (refreshTimer) clearInterval(refreshTimer)
    const plan = refreshPlan.value
    const intervalMs = plan.intervalMs
    syncLiveState()
    refreshTimer = setInterval(() => {
      refreshData({ silent: plan.mode === 'sync' })
      refreshSourceComparison()
    }, intervalMs)
  }

  const stopAutoRefresh = () => {
    if (refreshTimer) clearInterval(refreshTimer)
  }

  const unsubscribeRealtimePrices = () => {
    Array.from(subscribedSymbols.values()).forEach((subscription) => {
      subscription.unsubscribe()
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
    syncLiveState()

    scheduleFlashReset()
  }

  const syncRealtimeSubscriptions = () => {
    if (!wsConnected.value) {
      unsubscribeRealtimePrices()
      return
    }

    const nextSymbols = new Set(userSelectedSymbols.value.map(normalizeSymbol).filter(Boolean))

    Array.from(subscribedSymbols.keys()).forEach((symbol) => {
      if (!nextSymbols.has(symbol)) {
        subscribedSymbols.get(symbol)?.unsubscribe()
        subscribedSymbols.delete(symbol)
      }
    })

    nextSymbols.forEach((symbol) => {
      if (!subscribedSymbols.has(symbol)) {
        const subscription = subscribeToPriceUpdate(symbol, handleRealtimePriceUpdate)
        if (subscription) {
          subscribedSymbols.set(symbol, subscription)
        }
      }
    })

    realtimeSubscriptionCount.value = subscribedSymbols.size
    syncLiveState()
  }

  const handleWebSocketConnect = () => {
    wsConnected.value = true
    syncRealtimeSubscriptions()
    startAutoRefresh()
  }

  const handleWebSocketDisconnect = () => {
    wsConnected.value = false
    unsubscribeRealtimePrices()
    startAutoRefresh()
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
      await refreshSourceComparison()
    } catch (error) {
      ElMessage.error(error?.response?.data?.message || '保存失败')
    } finally {
      preferenceSaving.value = false
    }
  }

  const refreshDataInternal = async ({ silent = false } = {}) => {
    const requestGeneration = marketRequestGate.begin()
    if (!silent) {
      loading.value = true
    }
    try {
      let data

      // 首先尝试从后端获取
      try {
        const response = await getMarketList(undefined, { errorFeedback: 'inline' })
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
        if (!Array.isArray(data)) throw new Error('市场数据响应格式无效')
      } catch (e) {
        devWarn('后端市场数据获取失败:', e.message)
        throw e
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

      // 请求在途时到达的 WebSocket 行情不能被较早的 HTTP 快照覆盖。
      data = data.map((item) => {
        const current = marketData.value.find((row) => row.symbol === item.symbol)
        const incomingTime = parseDateTime(item.timestamp)?.getTime() ?? 0
        const currentTime = parseDateTime(current?.timestamp)?.getTime() ?? 0
        return currentTime > incomingTime
          ? {
              ...item,
              price: current.lastPrice,
              lastPrice: current.lastPrice,
              timestamp: current.timestamp
            }
          : item
      })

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
          change24h: item.change24h == null ? null : Number(item.change24h),
          volume24h:
            item.volume24h == null && item.volume == null
              ? null
              : Number(item.volume24h ?? item.volume),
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

      if (!marketRequestGate.isCurrent(requestGeneration)) return
      loadError.value = false
      marketErrorStatus.value = null
      marketData.value = newData
      syncLiveState()

      scheduleFlashReset()
    } catch (error) {
      if (!marketRequestGate.isCurrent(requestGeneration)) return
      devError('Failed to fetch market data:', error)
      loadError.value = error.message || '市场数据加载失败'
      marketErrorStatus.value = error.response?.status ?? null
      syncLiveState()
    } finally {
      if (!silent) {
        loading.value = false
      }
    }
  }

  const refreshData = (options = {}) => {
    if (refreshInFlight) return refreshInFlight
    const request = refreshDataInternal(options)
    refreshInFlight = request
      .then(
        (value) => value,
        (error) => {
          throw error
        }
      )
      .finally(() => {
        refreshInFlight = null
      })
    return refreshInFlight
  }

  const unwrapApiData = (response) =>
    response && response.code !== undefined && response.data !== undefined
      ? response.data
      : response

  const sourceHealthRequestGate = createLatestRequestGate()
  const loadSourceHealth = async ({ autoSelect = false } = {}) => {
    const generation = sourceHealthRequestGate.begin()
    const requestedSources = normalizedSelectedSources.value
    try {
      const data =
        unwrapApiData(await getSourceHealth(requestedSources, { errorFeedback: 'inline' })) || {}
      if (disposed || !sourceHealthRequestGate.isCurrent(generation)) return
      const connected = Array.isArray(data.connectedSources)
        ? data.connectedSources.map((source) => String(source).toLowerCase())
        : []
      sourceHealth.status = data.status || 'STARTING'
      sourceHealth.error = ''
      sourceHealth.selectedSourceCoverage = Number(
        data.selectedSourceCoverage ?? data.sourceCoverage ?? 0
      )
      sourceHealth.connectedSources = connected
      sourceHealth.connectivity =
        data.available === false || data.status === 'UNKNOWN'
          ? {}
          : data.selectedSourceConnectivity || {}
      if (autoSelect && !userTouchedSources.value && connected.length > 0) {
        sourceAutoSelecting.value = true
        selectedSources.value = connected.filter((source) => sourceOptions.includes(source))
        setTimeout(() => {
          sourceAutoSelecting.value = false
        }, 0)
      }
    } catch (error) {
      if (disposed || !sourceHealthRequestGate.isCurrent(generation)) return
      devWarn('多源连通性获取失败:', error)
      sourceHealth.status = 'UNKNOWN'
      sourceHealth.error = '来源连通状态获取失败，请刷新重试'
      sourceHealth.selectedSourceCoverage = 0
      sourceHealth.connectedSources = []
      sourceHealth.connectivity = {}
    }
  }

  // 健康证据和价格快照独立刷新，单个接口失败不能阻止另一个结果恢复。
  let comparisonRefreshInFlight = null
  const refreshSourceComparison = () => {
    const key = JSON.stringify([compareSymbol.value, normalizedSelectedSources.value])
    if (comparisonRefreshInFlight?.key === key) return comparisonRefreshInFlight.promise
    const entry = { key, promise: null }
    // 同查询慢请求复用；新查询仍由各自的代次门闩拒绝旧响应。
    entry.promise = Promise.all([loadSourceHealth(), loadCompareData()]).finally(() => {
      if (comparisonRefreshInFlight === entry) comparisonRefreshInFlight = null
    })
    comparisonRefreshInFlight = entry
    return entry.promise
  }
  const refreshWorkspace = (options = {}) =>
    Promise.all([refreshData(options), refreshSourceComparison()])

  const compareRequestGate = createLatestRequestGate()
  let compareQueryKey = null
  const loadCompareData = async () => {
    const generation = compareRequestGate.begin()
    const symbol = compareSymbol.value
    const sources = normalizedSelectedSources.value
    const queryKey = JSON.stringify([symbol, sources])
    // 只保留同一查询的快照；切换范围立即隐藏旧行，不能借刷新复用跨查询数据。
    if (compareQueryKey !== queryKey) compareRows.value = []
    compareQueryKey = queryKey
    compareLoading.value = true
    compareError.value = ''
    try {
      const fusedResp = await getMarketPrice(symbol, 'fused', sources, { errorFeedback: 'inline' })
      if (disposed || !compareRequestGate.isCurrent(generation)) return
      const fusedData = unwrapApiData(fusedResp) || {}

      const fusedPrice = parseFiniteNumber(fusedData?.price)
      const sourcePrices = fusedData?.sourcePrices || {}
      const sourceWeights = fusedData?.sourceWeights || {}
      const confidence = parseFiniteNumber(fusedData?.confidence)
      // 价差与逐源报价共用同一快照，避免并发请求跨越一次行情更新。
      const prices = sources
        .map((source) => Number(sourcePrices[source]))
        .filter((price) => Number.isFinite(price) && price > 0)
      const spread = prices.length >= 2 ? Math.max(...prices) - Math.min(...prices) : null
      const spreadPercent = spread === null ? null : (spread / Math.min(...prices)) * 100

      compareStats.fusedPrice = fusedPrice > 0 ? fusedPrice : null
      compareStats.quoteOrigin = fusedData?.quoteOrigin || 'UNKNOWN'
      compareStats.spread = spread
      compareStats.spreadPercent = spreadPercent
      compareStats.confidence = confidence
      compareStats.timestamp = fusedData?.timestamp || ''
      compareStats.sourceCoverage = parseFiniteNumber(fusedData?.sourceCoverage)
      compareStats.selectedSourceCount = Number(fusedData?.selectedSourceCount ?? sources.length)
      compareStats.connectedSourceCount = parseFiniteNumber(fusedData?.connectedSourceCount)

      compareRows.value = sources.map((source) => {
        const price = parseFiniteNumber(sourcePrices?.[source])
        const weight = parseFiniteNumber(sourceWeights?.[source])
        const available = price > 0
        const diff = fusedPrice > 0 && available ? price - fusedPrice : null
        const diffPct = fusedPrice > 0 && available ? (diff / fusedPrice) * 100 : null
        return {
          source,
          sourceLabel: source.toUpperCase(),
          price: available ? price : null,
          weight: Number.isFinite(weight) ? weight : null,
          rollingTrust: fusedData?.sourceRollingTrust?.[source],
          diff,
          diffPct,
          available
        }
      })
    } catch (error) {
      if (disposed || !compareRequestGate.isCurrent(generation)) return
      devWarn('多源对比数据获取失败:', error)
      compareError.value = error?.message || '多源对比数据暂不可用'
      compareStats.fusedPrice = null
      compareStats.quoteOrigin = 'UNKNOWN'
      compareStats.spread = null
      compareStats.spreadPercent = null
      compareStats.confidence = null
      compareStats.timestamp = ''
      compareStats.sourceCoverage = null
      compareStats.selectedSourceCount = 0
      compareStats.connectedSourceCount = 0
      compareRows.value = []
    } finally {
      if (compareRequestGate.isCurrent(generation)) compareLoading.value = false
    }
  }

  const loadFundingRateHistory = async () => {
    const requestGeneration = fundingRequestGate.begin()
    const requestedSymbol = currentSymbol.value
    fundingLoading.value = true
    fundingError.value = ''
    try {
      const payload = await getFundingRateHistory(requestedSymbol, {}, { errorFeedback: 'inline' })
      if (!fundingRequestGate.isCurrent(requestGeneration)) return
      const rows = payload.history
      fundingLatest.value = payload.latest
      fundingHistory.value = rows
      fundingCount.value = payload.count
      fundingProvenance.value = payload.provenance
      if (fundingProvenance.value !== 'OBSERVED') {
        fundingLatest.value = null
      }
    } catch (error) {
      if (!fundingRequestGate.isCurrent(requestGeneration)) return
      fundingLatest.value = null
      fundingHistory.value = []
      fundingCount.value = 0
      fundingProvenance.value = 'NO_SAMPLE'
      fundingError.value = error?.message || '资金费率数据暂不可用'
      devWarn(`Failed to load funding history for ${requestedSymbol}:`, error)
    } finally {
      if (fundingRequestGate.isCurrent(requestGeneration)) {
        fundingLoading.value = false
      }
    }
  }

  const fetchKlineData = async () => {
    const generation = klineRequestGate.begin()
    const symbol = currentSymbol.value
    const interval = klineInterval.value
    const focus = klineFocusWindow(historicalAt.value, interval)
    klineLoading.value = true
    // 查询上下文变更后不能继续显示上一交易对/周期的蜡烛和信号摘要。
    klineSnapshot.value = { times: [], openTimes: [], candlesticks: [] }
    for (const axis of klineChartOption.value.xAxis) axis.data = []
    for (const series of klineChartOption.value.series) {
      series.data = []
      series.markPoint = { data: [] }
      series.markLine = { data: [] }
    }
    klineChartOption.value.title.text = `${symbol} K线图（加载中）`
    klineChartOption.value = {
      ...klineChartOption.value,
      series: [...klineChartOption.value.series]
    }
    klineFocusStatus.value = focus ? `正在加载历史窗口：${formatDateTime(focus.timestamp)}` : ''
    try {
      let klineList = []

      // 首先尝试从后端获取
      // 注意：后端 /api/market/kline 返回结构是 ApiResponse<Map>，data 字段是
      // { symbol, interval, source, count, data: [<klines>] }
      // request.js 拦截器已剥到 ApiResponse 一层，所以这里 response.data 是上面的 Map，
      // 真正的 K线数组在 response.data.data。下面统一兜底 3 种历史形态：
      // ① response.data.data        ← 当前统一 API 正解
      // ② response.data 是 array    ← 旧版/某些 v1 接口
      // ③ response 本身是 array     ← 极端兼容情况
      if (focus) {
        const response = await getKlineData(symbol, interval, {
          startTime: focus.startTime,
          endTime: focus.endTime,
          limit: focus.limit
        })
        if (!klineRequestGate.isCurrent(generation)) return
        if (response.status === 'UNAVAILABLE')
          throw new Error(response.errorCode || '历史 K 线不可用')
        klineList = response.data
      } else {
        const response = await getMarketKline(symbol, interval, 'fused', 100, {
          errorFeedback: 'inline'
        })
        if (!klineRequestGate.isCurrent(generation)) return
        const inner = response?.data
        if (inner && Array.isArray(inner.data)) {
          klineList = inner.data
        } else if (Array.isArray(inner)) {
          klineList = inner
        } else if (Array.isArray(response)) {
          klineList = response
        }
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
        const chartColors = currentChartColors()
        const volumeData = sortedData.map((item) => ({
          value: parseFloat(item.volume),
          itemStyle: {
            color:
              parseFloat(item.close) >= parseFloat(item.open)
                ? chartColors['color-up']
                : chartColors['color-down']
          }
        }))

        klineChartOption.value.xAxis[0].data = times
        klineChartOption.value.xAxis[1].data = times
        klineChartOption.value.series[0].data = candlestickData
        klineChartOption.value.series[1].data = volumeData
        klineChartOption.value.title.text = `${currentSymbol.value} K线图`

        // 同步快照供 overlay 使用，并重新计算 markPoint/markLine
        klineSnapshot.value = {
          times,
          openTimes: sortedData.map((item) => parseDateTime(item.openTime)?.getTime() || 0),
          candlesticks: candlestickData
        }
        const index = focusedCandleIndex(sortedData, focus)
        klineSnapshot.value.focusIndex = index
        if (focus) {
          klineFocusStatus.value =
            index >= 0
              ? `历史窗口 · 已定位 ${formatDateTime(focus.timestamp)}（本地）`
              : `历史窗口 · 目标 ${formatDateTime(focus.timestamp)} 无对应 K 线`
        }
        klineOverlays.applyAndForward()

        devLog(`K线图更新成功: ${candlestickData.length}根K线`)
      } else {
        if (focus)
          klineFocusStatus.value = `历史窗口暂无数据：${formatDateTime(focus.timestamp)}（本地）`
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
      if (!klineRequestGate.isCurrent(generation)) return
      klineFocusStatus.value = focus ? '历史窗口加载失败，请重试或返回最新行情' : 'K 线加载失败'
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
      if (klineRequestGate.isCurrent(generation)) klineLoading.value = false
    }
  }

  const viewDetail = (symbol) => {
    currentSymbol.value = symbol
  }

  // K线信号 / 支撑压力位叠加
  // 维护当前 K 线的"原始"快照，供 overlay 计算坐标使用
  const klineSnapshot = ref({ times: [], openTimes: [], candlesticks: [] })

  const klineOverlays = useKlineOverlays({
    symbol: currentSymbol,
    timeframe: klineInterval,
    getKlineSnapshot: () => klineSnapshot.value,
    getChartColors: currentChartColors,
    applyOverlays: (overlay) => {
      // 把 overlay 注入 candlestick series 的 markPoint / markLine
      const series = klineChartOption.value?.series
      if (!Array.isArray(series) || series.length === 0) return
      const candlestickSeries = series[0]
      if (!candlestickSeries) return
      // 实时支撑位不叠加到历史窗口；只保留本次历史目标的定位线。
      candlestickSeries.markPoint = historicalAt.value ? { data: [] } : overlay.markPoint
      const focusIndex = klineSnapshot.value.focusIndex ?? -1
      candlestickSeries.markLine = historicalAt.value
        ? {
            symbol: ['none', 'none'],
            data:
              focusIndex >= 0
                ? [{ xAxis: focusIndex, name: '目标时刻', label: { formatter: '目标时刻' } }]
                : []
          }
        : overlay.markLine
      // 触发 vue-echarts 重新渲染（直接替换 series 数组引用）
      klineChartOption.value = {
        ...klineChartOption.value,
        series: [...series]
      }
    }
  })

  // canvas 无法解析 CSS var；主题变化时重新读取语义 token，并刷新业务数据色。
  watch(resolvedTheme, () => {
    const colors = currentChartColors()
    const sourceSeries = klineChartOption.value?.series
    if (!Array.isArray(sourceSeries) || sourceSeries.length < 2) return
    const candles = klineSnapshot.value.candlesticks
    const candlestickSeries = {
      ...sourceSeries[0],
      itemStyle: {
        color: colors['color-up'],
        color0: colors['color-down'],
        borderColor: colors['color-up'],
        borderColor0: colors['color-down']
      }
    }
    const volumeSeries = {
      ...sourceSeries[1],
      data: sourceSeries[1].data.map((item, index) => {
        const candle = candles[index]
        const isUp = Array.isArray(candle) && candle[1] >= candle[0]
        return {
          ...item,
          itemStyle: { color: isUp ? colors['color-up'] : colors['color-down'] }
        }
      })
    }
    klineChartOption.value = {
      ...klineChartOption.value,
      series: [candlestickSeries, volumeSeries]
    }
    klineOverlays.applyAndForward()
  })

  watch([currentSymbol, klineInterval, historicalAt], ([symbol], [previousSymbol]) => {
    fetchKlineData()
    if (symbol !== previousSymbol) {
      loadFundingRateHistory()
    }
    // 切换 symbol/周期时也重新拉信号 + 支撑压力位
    klineOverlays.fetchOverlays()
  })

  watch(compareSymbol, () => {
    refreshSourceComparison()
  })

  watch(
    () => selectedSources.value.join(','),
    async () => {
      if (!sourceAutoSelecting.value) {
        userTouchedSources.value = true
      }
      await refreshSourceComparison()
    }
  )

  // 只监听数组身份变化（add/remove/replace），避免对每个元素属性都做深度 diff
  watch(
    () => userSelectedSymbols.value && userSelectedSymbols.value.length,
    () => {
      syncRealtimeSubscriptions()
      startAutoRefresh()
    }
  )

  watch(refreshPlan, () => {
    startAutoRefresh()
  })

  // 从告警跳转：?symbol=&at=&alertId= → 预选交易对并提示告警时刻。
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
    historicalAt.value = klineFocusWindow(route?.query?.at, klineInterval.value)?.timestamp ?? null
  }

  watch(
    () => [route?.query?.symbol, route?.query?.at],
    () => {
      if (!initialLoading.value) applyRouteFocus()
    }
  )

  onMounted(async () => {
    if (pageRefresh) pageRefresh.value = refreshWorkspace
    try {
      onWebSocketEvent('connect', handleWebSocketConnect)
      onWebSocketEvent('disconnect', handleWebSocketDisconnect)
      wsConnected.value = getConnectionStatus()
      await Promise.all([loadUserSymbolPreferences(), loadSupportedQuoteCurrencies()])
      if (disposed) return
      applyRouteFocus()
      await loadSourceHealth({ autoSelect: true })
      if (disposed) return
      await refreshData()
      if (disposed) return
      fetchKlineData()
      loadFundingRateHistory()
      refreshSourceComparison()
      // 初始挂载时同步拉一次 overlay 数据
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
    disposed = true
    klineRequestGate.invalidate()
    marketRequestGate.invalidate()
    compareRequestGate.invalidate()
    sourceHealthRequestGate.invalidate()
    if (pageRefresh?.value === refreshWorkspace) pageRefresh.value = null
    fundingRequestGate.invalidate()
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
    refreshPlan,
    loading,
    refreshData,
    marketData,
    upCount,
    downCount,
    compareSymbol,
    selectedSources,
    sourceOptions,
    sourceHealth,
    compareSymbolOptions,
    compareLoading,
    compareError,
    compareDataState,
    compareStats,
    compareRows,
    compareDisplayTimestamp,
    loadCompareData,
    refreshSourceComparison,
    searchKeyword,
    sortBy,
    openPreferenceDialog,
    filteredMarketData,
    initialLoading,
    loadError,
    marketDataState,
    visibleCardCount,
    showMoreCards,
    viewDetail,
    currentSymbol,
    klineInterval,
    klineLoading,
    klineChartOption,
    historicalAt,
    klineFocusStatus,
    returnToLatest,
    fetchKlineData,
    fundingLoading,
    fundingLatest,
    fundingHistory,
    fundingCount,
    fundingProvenance,
    fundingError,
    fundingDataState,
    loadFundingRateHistory,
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
    // K线信号叠加状态与切换
    klineShowSignals: klineOverlays.showSignals,
    klineShowLevels: klineOverlays.showLevels,
    klineSignalCount: klineOverlays.signalCount,
    klineHasLevels: klineOverlays.hasLevels
  }
}
