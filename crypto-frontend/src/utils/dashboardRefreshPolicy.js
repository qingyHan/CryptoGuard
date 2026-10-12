import {
  MARKET_REFRESH_INTERVAL_FALLBACK_MS,
  MARKET_REFRESH_INTERVAL_SYNC_MS
} from './marketRefreshPolicy'

export const DASHBOARD_ALERT_SYNC_INTERVAL_LIVE_MS = 60000
export const DASHBOARD_KLINE_SYNC_INTERVAL_LIVE_MS = 30000

/**
 * @param {{websocketConnected: boolean, priceSubscriptionsCount: number}} connection
 * @returns {{marketSyncMs: number, alertsSyncMs: number, klineSyncMs: number,
 * mode: 'sync'|'fallback', reason: string}}
 */
export function resolveDashboardRefreshPlan({ websocketConnected, priceSubscriptionsCount }) {
  const realtimeReady = Boolean(websocketConnected) && Number(priceSubscriptionsCount || 0) > 0

  if (realtimeReady) {
    return {
      marketSyncMs: MARKET_REFRESH_INTERVAL_SYNC_MS,
      alertsSyncMs: DASHBOARD_ALERT_SYNC_INTERVAL_LIVE_MS,
      klineSyncMs: DASHBOARD_KLINE_SYNC_INTERVAL_LIVE_MS,
      mode: 'sync',
      reason: 'websocket_live'
    }
  }

  return {
    marketSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
    alertsSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
    klineSyncMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
    mode: 'fallback',
    reason: websocketConnected ? 'websocket_without_symbol_subscription' : 'websocket_offline'
  }
}
