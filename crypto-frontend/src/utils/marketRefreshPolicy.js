export const MARKET_REFRESH_INTERVAL_SYNC_MS = 15000
export const MARKET_REFRESH_INTERVAL_FALLBACK_MS = 3000

/**
 * @param {{websocketConnected: boolean, subscribedSymbolsCount: number}} connection
 * @returns {{mode: 'sync'|'fallback', intervalMs: number, label: string, reason: string}}
 */
export function resolveMarketRefreshPlan({ websocketConnected, subscribedSymbolsCount }) {
  const connected = Boolean(websocketConnected)
  const subscriptionCount = Number.isFinite(Number(subscribedSymbolsCount))
    ? Number(subscribedSymbolsCount)
    : 0
  const realtimeReady = connected && subscriptionCount > 0

  if (realtimeReady) {
    return {
      mode: 'sync',
      intervalMs: MARKET_REFRESH_INTERVAL_SYNC_MS,
      label: '下次同步',
      reason: 'websocket_live'
    }
  }

  return {
    mode: 'fallback',
    intervalMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
    label: '下次轮询',
    reason: connected ? 'websocket_without_symbol_subscription' : 'websocket_offline'
  }
}
