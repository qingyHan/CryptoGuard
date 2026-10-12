import { resolveMarketRefreshPlan } from '../../src/utils/marketRefreshPolicy.js'
import { resolveDashboardRefreshPlan } from '../../src/utils/dashboardRefreshPolicy.js'

const market = resolveMarketRefreshPlan({ websocketConnected: true, subscribedSymbolsCount: 2 })
market.intervalMs.toFixed(0)
const dashboard = resolveDashboardRefreshPlan({
  websocketConnected: false,
  priceSubscriptionsCount: 0
})
dashboard.marketSyncMs.toFixed(0)

// @ts-expect-error A connected socket alone does not prove a subscription exists.
resolveMarketRefreshPlan({ websocketConnected: true })
// @ts-expect-error A string connection flag is truthy even when its text says false.
resolveDashboardRefreshPlan({ websocketConnected: 'false', priceSubscriptionsCount: 0 })
