import { describe, it, expect, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useAppStore, useMarketStore } from './index'

describe('useAppStore', () => {
  let store

  beforeEach(() => {
    setActivePinia(createPinia())
    store = useAppStore()
  })

  it('should have correct initial state', () => {
    expect(store.wsConnected).toBe(false)
    expect(store.wsReconnecting).toBe(false)
    expect(store.systemHealth).toBe('checking')
    expect(store.lastDataUpdate).toBeNull()
    expect(store.latestAlerts).toEqual([])
    expect(store.unreadAlertCount).toBe(0)
    expect(store.isOnline).toBe(true)
  })

  it('should have default service status', () => {
    expect(store.serviceStatus).toEqual({
      api: 'unknown',
      flink: 'unknown',
      kafka: 'unknown',
      clickhouse: 'unknown',
      sources: 'unknown'
    })
  })

  describe('setWsConnected', () => {
    it('should set connected state and clear reconnecting', () => {
      store.setWsReconnecting(true)
      store.setWsConnected(true)
      expect(store.wsConnected).toBe(true)
      expect(store.wsReconnecting).toBe(false)
      expect(store.systemHealth).toBe('checking')
    })

    it('should set disconnected state', () => {
      store.setWsConnected(false)
      expect(store.wsConnected).toBe(false)
    })
  })

  describe('setWsReconnecting', () => {
    it('should set reconnecting without overwriting service health', () => {
      store.setWsReconnecting(true)
      expect(store.wsReconnecting).toBe(true)
      expect(store.systemHealth).toBe('checking')
    })
  })

  describe('updatePrice', () => {
    // realtimePrices 已改为 shallowRef(Map)；API 改用 .get()
    it('should update price for a symbol', () => {
      const priceData = { price: 50000, change24h: 2.5 }
      store.updatePrice('BTC-USDT', priceData)
      const entry = store.realtimePrices.get('BTC-USDT')
      expect(entry).toBeDefined()
      expect(entry.price).toBe(50000)
      expect(entry.change24h).toBe(2.5)
      expect(entry.updatedAt).toBeDefined()
      expect(store.lastDataUpdate).toBeInstanceOf(Date)
    })

    it('should overwrite previous price', () => {
      store.updatePrice('ETH-USDT', { price: 3000 })
      store.updatePrice('ETH-USDT', { price: 3100 })
      expect(store.realtimePrices.get('ETH-USDT').price).toBe(3100)
    })

    it('accepts newer trust status and source time without a price change', () => {
      const current = { okx: { status: 'CURRENT', score: 1, effectiveFactor: 1 } }
      const stale = { okx: { status: 'STALE', score: null, effectiveFactor: 1 } }
      store.updatePrice('BTC-USDT', {
        price: 100,
        timestamp: '2026-09-19T00:00:00Z',
        sourceEventTimes: { okx: 1789776000000 },
        sourceRollingTrust: current
      })
      store.updatePrice('BTC-USDT', {
        price: 100,
        timestamp: '2026-09-19T00:00:01Z',
        sourceEventTimes: { okx: 1789776001000 },
        sourceRollingTrust: stale
      })
      const snapshot = store.realtimePrices.get('BTC-USDT')
      expect(snapshot.price).toBe(100)
      expect(snapshot.sourceRollingTrust).toEqual(stale)
      expect(snapshot.sourceEventTimes.okx).toBe(1789776001000)
    })

    it('preserves source freshness metadata when a list snapshot omits it', () => {
      const sourceEventTimes = { okx: Date.now() - 100 }
      store.updatePrice('BTC-USDT', {
        price: 50000,
        sourcePrices: { okx: 50000 },
        sourceEventTimes,
        timestamp: new Date(sourceEventTimes.okx).toISOString()
      })
      store.updatePrice('BTC-USDT', {
        price: 50001,
        timestamp: new Date().toISOString(),
        source: 'api-polling'
      })

      expect(store.realtimePrices.get('BTC-USDT').sourceEventTimes).toEqual(sourceEventTimes)
      expect(store.realtimePrices.get('BTC-USDT').sourcePrices).toEqual({ okx: 50000 })
    })
  })

  describe('addAlert', () => {
    it('keeps unread count and severity stable under replay and escalation', () => {
      store.addAlert({ id: 9, isRead: true, dedupCount: 1 })
      store.addAlert({ id: 9, isRead: false, dedupCount: 2, severity: 'CRITICAL' })
      store.addAlert({ id: 9, isRead: true, dedupCount: 1, severity: 'HIGH' })
      expect(store.latestAlerts).toHaveLength(1)
      expect(store.latestAlerts[0].severity).toBe('CRITICAL')
      expect(store.unreadAlertCount).toBe(1)
    })

    it('deduplicates notification retries but retains distinct escalations', () => {
      store.addNotification({ notificationId: 'alert:1:1:42', message: 'first' })
      store.addNotification({ notificationId: 'alert:1:1:42', message: 'first' })
      store.addNotification({ notificationId: 'alert:1:2:42', message: 'escalated' })
      expect(store.latestNotifications).toHaveLength(2)
      expect(store.unreadNotificationCount).toBe(2)
    })
    it('should prepend alert to the list', () => {
      store.addAlert({ id: 1, message: 'BTC spike', isRead: true })
      store.addAlert({ id: 2, message: 'ETH drop', isRead: true })
      expect(store.latestAlerts.length).toBe(2)
      expect(store.latestAlerts[0].id).toBe(2) // newest first
    })

    it('should increment unread count for unread alerts', () => {
      store.addAlert({ id: 1, message: 'Alert 1', isRead: false })
      store.addAlert({ id: 2, message: 'Alert 2', isRead: false })
      store.addAlert({ id: 3, message: 'Alert 3', isRead: true })
      expect(store.unreadAlertCount).toBe(2)
    })

    it('should cap alerts at 50', () => {
      for (let i = 0; i < 55; i++) {
        store.addAlert({ id: i, message: `Alert ${i}`, isRead: true })
      }
      expect(store.latestAlerts.length).toBe(50)
    })
  })

  describe('updateServiceStatus', () => {
    it('should update known service status', () => {
      store.updateServiceStatus('kafka', 'healthy')
      expect(store.serviceStatus.kafka).toBe('healthy')
      expect(store.systemHealth).toBe('checking')
    })

    it('derives global health from all service states instead of websocket transport', () => {
      store.setWsConnected(true)
      expect(store.systemHealth).toBe('checking')

      for (const service of ['api', 'flink', 'kafka', 'clickhouse', 'sources']) {
        store.updateServiceStatus(service, 'healthy')
      }
      expect(store.systemHealth).toBe('healthy')

      store.updateServiceStatus('flink', 'warning')
      expect(store.systemHealth).toBe('degraded')
    })

    it('should ignore unknown service keys', () => {
      store.updateServiceStatus('nonexistent', 'healthy')
      expect(store.serviceStatus.nonexistent).toBeUndefined()
    })
  })

  describe('setUnreadCount', () => {
    it('should set unread count directly', () => {
      store.setUnreadCount(42)
      expect(store.unreadAlertCount).toBe(42)
    })

    it.each([-1, 1.5, '7', null, true, Number.MAX_SAFE_INTEGER + 1])(
      'should reject invalid count %j without changing state',
      (count) => {
        store.setUnreadCount(9)
        expect(store.setUnreadCount(count)).toBe(false)
        expect(store.unreadAlertCount).toBe(9)
      }
    )
  })

  describe('isOnline computed', () => {
    it('should be online when ws connected', () => {
      store.setWsConnected(true)
      expect(store.isOnline).toBe(true)
    })

    it('should be online when health is not offline', () => {
      store.wsConnected = false
      store.systemHealth = 'degraded'
      expect(store.isOnline).toBe(true)
    })

    it('should be offline only when both ws disconnected and health is offline', () => {
      store.wsConnected = false
      store.systemHealth = 'offline'
      expect(store.isOnline).toBe(false)
    })
  })
})

describe('useMarketStore', () => {
  let store

  beforeEach(() => {
    setActivePinia(createPinia())
    store = useMarketStore()
  })

  it('should have correct initial state', () => {
    expect(store.selectedSymbol).toBe('BTC-USDT')
    expect(store.klineInterval).toBe('1h')
    expect(store.symbols.length).toBeGreaterThan(0)
    expect(store.symbols).toContain('BTC-USDT')
    expect(store.symbols).toContain('ETH-USDT')
  })

  describe('setSelectedSymbol', () => {
    it('should update selected symbol', () => {
      store.setSelectedSymbol('SOL-USDT')
      expect(store.selectedSymbol).toBe('SOL-USDT')
    })
  })

  describe('setKlineInterval', () => {
    it('should update kline interval', () => {
      store.setKlineInterval('4h')
      expect(store.klineInterval).toBe('4h')
    })
  })

  describe('cacheMarketData', () => {
    it('should cache market data with timestamp', () => {
      const data = { price: 50000, volume: 1000000 }
      store.cacheMarketData('BTC-USDT', data)
      expect(store.marketDataCache['BTC-USDT']).toBeDefined()
      expect(store.marketDataCache['BTC-USDT'].data).toEqual(data)
      expect(store.marketDataCache['BTC-USDT'].timestamp).toBeDefined()
    })
  })

  describe('cacheKlineData & getCachedKlineData', () => {
    it('should cache kline data by symbol and interval', () => {
      const data = [{ open: 100, close: 105 }]
      store.cacheKlineData('BTC-USDT', '1h', data)
      expect(store.klineDataCache['BTC-USDT_1h']).toBeDefined()
      expect(store.klineDataCache['BTC-USDT_1h'].data).toEqual(data)
    })

    it('should return cached data when within maxAge', () => {
      const data = [{ open: 100, close: 105 }]
      store.cacheKlineData('BTC-USDT', '1h', data)
      const result = store.getCachedKlineData('BTC-USDT', '1h', 60000)
      expect(result).toEqual(data)
    })

    it('should return null for expired cache', () => {
      const data = [{ open: 100 }]
      store.cacheKlineData('BTC-USDT', '1h', data)
      // Set timestamp to the past
      store.klineDataCache['BTC-USDT_1h'].timestamp = Date.now() - 120000
      const result = store.getCachedKlineData('BTC-USDT', '1h', 60000)
      expect(result).toBeNull()
    })

    it('should return null for non-existent cache', () => {
      const result = store.getCachedKlineData('UNKNOWN', '1d', 60000)
      expect(result).toBeNull()
    })
  })
})
