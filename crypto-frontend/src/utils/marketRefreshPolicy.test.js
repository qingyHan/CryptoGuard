import { describe, expect, it } from 'vitest'
import {
  MARKET_REFRESH_INTERVAL_FALLBACK_MS,
  MARKET_REFRESH_INTERVAL_SYNC_MS,
  resolveMarketRefreshPlan
} from './marketRefreshPolicy'

describe('marketRefreshPolicy', () => {
  it('should use low-frequency sync plan when websocket is connected and symbol subscriptions are active', () => {
    const plan = resolveMarketRefreshPlan({
      websocketConnected: true,
      subscribedSymbolsCount: 4
    })

    expect(plan).toEqual({
      mode: 'sync',
      intervalMs: MARKET_REFRESH_INTERVAL_SYNC_MS,
      label: '下次同步',
      reason: 'websocket_live'
    })
  })

  it('should use fallback polling when websocket is offline', () => {
    const plan = resolveMarketRefreshPlan({
      websocketConnected: false,
      subscribedSymbolsCount: 4
    })

    expect(plan).toEqual({
      mode: 'fallback',
      intervalMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      label: '下次轮询',
      reason: 'websocket_offline'
    })
  })

  it('should keep fallback polling when websocket is connected but subscriptions are not ready', () => {
    const plan = resolveMarketRefreshPlan({
      websocketConnected: true,
      subscribedSymbolsCount: 0
    })

    expect(plan).toEqual({
      mode: 'fallback',
      intervalMs: MARKET_REFRESH_INTERVAL_FALLBACK_MS,
      label: '下次轮询',
      reason: 'websocket_without_symbol_subscription'
    })
  })
})
