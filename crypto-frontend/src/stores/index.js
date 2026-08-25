import { defineStore } from 'pinia'
import { ref, computed, shallowRef, triggerRef } from 'vue'

/**
 * 全局应用状态管理
 */
export const useAppStore = defineStore('app', () => {
  // WebSocket 连接状态
  const wsConnected = ref(false)
  const wsReconnecting = ref(false)

  // 系统状态
  const systemHealth = ref('checking') // checking, healthy, degraded, offline
  const lastDataUpdate = ref(null)

  // 服务状态
  const serviceStatus = ref({
    api: 'unknown',
    flink: 'unknown',
    kafka: 'unknown',
    clickhouse: 'unknown'
  })

  // [H-W5] 高频更新的 realtimePrices 改 shallowRef + Map，避免深度响应在每个 tick 都走全树 diff
  const realtimePrices = shallowRef(new Map())
  const latestAlerts = ref([])
  const latestNotifications = ref([])
  const unreadAlertCount = ref(0)
  const unreadNotificationCount = ref(0)

  // 计算属性
  const isOnline = computed(() => wsConnected.value || systemHealth.value !== 'offline')

  // Actions
  const setWsConnected = (status) => {
    wsConnected.value = status
    if (status) {
      wsReconnecting.value = false
    }
  }

  const setWsReconnecting = (status) => {
    wsReconnecting.value = status
  }

  const updatePrice = (symbol, priceData) => {
    // [H-W5] Map.set 是 O(1)，外加 triggerRef 显式触发，比深响应 ref({}) 高效得多
    realtimePrices.value.set(symbol, {
      ...priceData,
      updatedAt: Date.now()
    })
    triggerRef(realtimePrices)
    lastDataUpdate.value = new Date()
  }

  const addAlert = (alert) => {
    // [H-W6] 单次赋值代替 unshift+条件 slice，避免两次触发响应
    const next = [alert, ...latestAlerts.value]
    latestAlerts.value = next.length > 50 ? next.slice(0, 50) : next
    if (!alert.isRead) {
      unreadAlertCount.value++
    }
  }

  const addNotification = (notification) => {
    latestNotifications.value.unshift(notification)
    if (latestNotifications.value.length > 50) {
      latestNotifications.value = latestNotifications.value.slice(0, 50)
    }
    unreadNotificationCount.value++
  }

  const updateServiceStatus = (service, status) => {
    if (serviceStatus.value[service] !== undefined) {
      serviceStatus.value[service] = status
      const values = Object.values(serviceStatus.value)
      if (values.some((value) => value === 'error' || value === 'offline')) {
        systemHealth.value = 'degraded'
      } else if (values.some((value) => value === 'warning' || value === 'degraded')) {
        systemHealth.value = 'degraded'
      } else if (values.every((value) => value === 'healthy')) {
        systemHealth.value = 'healthy'
      } else {
        systemHealth.value = 'checking'
      }
    }
  }

  const setUnreadCount = (count) => {
    unreadAlertCount.value = count
  }

  const setUnreadNotificationCount = (count) => {
    unreadNotificationCount.value = count
  }

  return {
    // State
    wsConnected,
    wsReconnecting,
    systemHealth,
    lastDataUpdate,
    serviceStatus,
    realtimePrices,
    latestAlerts,
    latestNotifications,
    unreadAlertCount,
    unreadNotificationCount,
    // Computed
    isOnline,
    // Actions
    setWsConnected,
    setWsReconnecting,
    updatePrice,
    addAlert,
    addNotification,
    updateServiceStatus,
    setUnreadCount,
    setUnreadNotificationCount
  }
})

/**
 * 市场数据状态管理
 */
export const useMarketStore = defineStore('market', () => {
  const symbols = ref(['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT', 'XRP-USDT', 'ADA-USDT'])
  const selectedSymbol = ref('BTC-USDT')
  const klineInterval = ref('1h')

  // 市场数据缓存
  // [M-W1] 简易 LRU：每种 cache 容量上限 200，超出删除最早条目，
  // 避免长时间停留在 Market 页时无界增长。
  const marketDataCache = ref({})
  const klineDataCache = ref({})
  const MARKET_CACHE_LIMIT = 200
  const KLINE_CACHE_LIMIT = 200

  function evictOldest(cacheObj, limit) {
    const keys = Object.keys(cacheObj)
    if (keys.length <= limit) return
    let oldestKey = null
    let oldestTs = Infinity
    for (const k of keys) {
      const ts = cacheObj[k] && cacheObj[k].timestamp
      if (ts !== undefined && ts < oldestTs) {
        oldestTs = ts
        oldestKey = k
      }
    }
    if (oldestKey) delete cacheObj[oldestKey]
  }

  const setSelectedSymbol = (symbol) => {
    selectedSymbol.value = symbol
  }

  const setKlineInterval = (interval) => {
    klineInterval.value = interval
  }

  const cacheMarketData = (symbol, data) => {
    marketDataCache.value[symbol] = {
      data,
      timestamp: Date.now()
    }
    evictOldest(marketDataCache.value, MARKET_CACHE_LIMIT)
  }

  const cacheKlineData = (symbol, interval, data) => {
    const key = `${symbol}_${interval}`
    klineDataCache.value[key] = {
      data,
      timestamp: Date.now()
    }
    evictOldest(klineDataCache.value, KLINE_CACHE_LIMIT)
  }

  const getCachedKlineData = (symbol, interval, maxAge = 60000) => {
    const key = `${symbol}_${interval}`
    const cached = klineDataCache.value[key]
    if (cached && Date.now() - cached.timestamp < maxAge) {
      return cached.data
    }
    return null
  }

  return {
    symbols,
    selectedSymbol,
    klineInterval,
    marketDataCache,
    klineDataCache,
    setSelectedSymbol,
    setKlineInterval,
    cacheMarketData,
    cacheKlineData,
    getCachedKlineData
  }
})
