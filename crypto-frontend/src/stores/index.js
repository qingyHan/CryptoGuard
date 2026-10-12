import { defineStore } from 'pinia'
import { ref, computed, shallowRef, triggerRef } from 'vue'
import { parseDateTime } from '@/utils/datetime'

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
    clickhouse: 'unknown',
    sources: 'unknown'
  })

  // 高频更新的 realtimePrices 改 shallowRef + Map，避免深度响应在每个 tick 都走全树 diff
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
    const eventTime =
      parseDateTime(priceData.timestamp ?? priceData.updateTime ?? priceData.time)?.getTime() ??
      null
    const previous = realtimePrices.value.get(symbol)
    // HTTP 快照不能覆盖更新的推送；缺失时间不能被标为当前行情。
    if (previous?.eventTime && (!eventTime || eventTime < previous.eventTime)) return
    // Map.set 是 O(1)，外加 triggerRef 显式触发，比深响应 ref({}) 高效得多
    const hasSourceEventTimes = Object.prototype.hasOwnProperty.call(priceData, 'sourceEventTimes')
    // 市场列表轮询只携带融合快照，不携带逐源时间；保留上一次完整报价的来源元数据，
    // 避免轮询覆盖 WebSocket/price 快照后顶部新鲜度退回“时间未知”。
    realtimePrices.value.set(symbol, {
      ...previous,
      ...priceData,
      sourceEventTimes: hasSourceEventTimes
        ? priceData.sourceEventTimes
        : previous?.sourceEventTimes,
      eventTime,
      updatedAt: Date.now()
    })
    triggerRef(realtimePrices)
    lastDataUpdate.value = new Date()
  }

  // 空快照或权限撤销时移除旧报价，不让其他组件继续把缓存当当前数据。
  const clearPrice = (symbol) => {
    if (realtimePrices.value.delete(symbol)) triggerRef(realtimePrices)
  }

  const addAlert = (alert) => {
    if (!alert || typeof alert !== 'object') return
    const incomingId = alert.id ?? alert.alertId ?? alert.externalAlertId
    const duplicateIndex =
      incomingId == null
        ? -1
        : latestAlerts.value.findIndex(
            (item) =>
              String(item?.id ?? item?.alertId ?? item?.externalAlertId) === String(incomingId)
          )
    // 轮询与 WebSocket 可能同时交付同一条告警；按稳定 ID 合并，避免重复展示和计数。
    if (duplicateIndex >= 0) {
      const existing = latestAlerts.value[duplicateIndex]
      if ((alert.dedupCount ?? 1) < (existing.dedupCount ?? 1)) return
      const incomingTime = parseDateTime(alert.updatedAt)?.getTime()
      const existingTime = parseDateTime(existing.updatedAt)?.getTime()
      if (incomingTime && existingTime && incomingTime < existingTime) return
      const merged = { ...existing, ...alert }
      unreadAlertCount.value = Math.max(
        0,
        unreadAlertCount.value + Number(!merged.isRead) - Number(!existing.isRead)
      )
      latestAlerts.value = [
        merged,
        ...latestAlerts.value.filter((_, index) => index !== duplicateIndex)
      ]
      return
    }
    const next = [alert, ...latestAlerts.value]
    latestAlerts.value = next.length > 50 ? next.slice(0, 50) : next
    if (!alert.isRead) {
      unreadAlertCount.value++
    }
  }

  const addNotification = (notification) => {
    if (!notification || typeof notification !== 'object') return
    const id = notification.notificationId ?? notification.idempotencyKey ?? notification.id
    if (
      id != null &&
      latestNotifications.value.some(
        (item) => String(item.notificationId ?? item.idempotencyKey ?? item.id) === String(id)
      )
    )
      return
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
    if (!Number.isSafeInteger(count) || count < 0) return false
    unreadAlertCount.value = count
    return true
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
    clearPrice,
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
  // 简易 LRU：每种 cache 容量上限 200，超出删除最早条目，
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
