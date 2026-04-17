import { describe, expect, it } from 'vitest'
import {
  DASHBOARD_ALERT_SYNC_INTERVAL_LIVE_MS,
  DASHBOARD_KLINE_SYNC_INTERVAL_LIVE_MS,
  resolveDashboardRefreshPlan
} from './dashboardRefreshPolicy'
import {
  MARKET_REFRESH_INTERVAL_FALLBACK_MS,
  MARKET_REFRESH_INTERVAL_SYNC_MS
} from './marketRefreshPolicy'

describe('dashboardRefreshPolicy', () => {
  it('should use websocket-friendly sync cadence when price subscriptions are active', () => {
    const plan = resolveDashboardRefreshPlan({
      websocketConnected: true,
      priceSubscriptionsCount: 2
    })

    expect(plan).toEqual({
      marketSyncMs: MARKET_REFRESH_INTERVAL_SYNC_MS,
      alertsSyncMs: DASHBOARD_ALERT_SYNC_INTERVAL_LIVE_MS,
      klineSyncMs: DASHBOARD_KLINE_SYNC_INTERVAL_LIVE_MS,
      mode: 'sync',
      reason: 'websocket_live'
    })
  })

  it('should fallback to fast polling when websocket is offline', () => {
    const plan = resolveDashboardRefreshPlan({
      websocketConnected: false,
      priceSubscriptionsCount: 2
    })

    expect(plan).toEqual({
      marketSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      alertsSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      klineSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      mode: 'fallback',
      reason: 'websocket_offline'
    })
  })

  it('should stay on fallback cadence when websocket is connected but subscriptions are not ready', () => {
    const plan = resolveDashboardRefreshPlan({
      websocketConnected: true,
      priceSubscriptionsCount: 0
    })

    expect(plan).toEqual({
      marketSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      alertsSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      klineSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      mode: 'fallback',
      reason: 'websocket_without_symbol_subscription'
    })
  })
})
