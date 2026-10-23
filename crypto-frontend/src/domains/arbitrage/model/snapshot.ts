/**
 * What `GET /arbitrage/opportunities` says about a window: the opportunities (at most `limit`), the
 * backend's summary over a larger sample, the busiest routes and pairs, and the health of each source.
 * The backend's average and largest spreads mix gross and net spreads (they average `spread_pct` of
 * both sources), so they are kept apart from the net figures the page computes itself; over an empty
 * window they are unknown, whether the backend writes null or 0.
 */
import { countIn, isRecord, momentIn, numberIn, recordAt, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

import { opportunityFrom, type Opportunity, type Route } from './opportunity'

interface ArbitrageSummary {
  /** Opportunities in the window (merged across sources); a count, so 0 is a measurement. */
  total: number | undefined
  last24h: number | undefined
  activeSymbols: number | undefined
  /** Gross and net mixed (see the module note); unknown over an empty window. */
  mixedAvgPct: number | undefined
  mixedMaxPct: number | undefined
  latestAt: number | undefined
}

interface RouteActivity {
  route: Route
  count: number | undefined
  avgPct: number | undefined
  maxPct: number | undefined
}

interface SymbolActivity {
  symbol: string
  count: number | undefined
  maxPct: number | undefined
}

export interface SourceHealth {
  /** Switched on in the backend's configuration. */
  enabled: boolean | undefined
  /** Opportunities it reported in the window. */
  count: number | undefined
  recent: boolean | undefined
}

export interface ArbitrageSnapshot {
  summary: ArbitrageSummary
  routes: readonly RouteActivity[]
  symbols: readonly SymbolActivity[]
  independent: SourceHealth
  mainline: SourceHealth
  items: readonly Opportunity[]
}

const flagIn = (fields: Fields, name: string): boolean | undefined => {
  const value = fields[name]
  return typeof value === 'boolean' ? value : undefined
}

function routeActivityFrom(fields: Fields): RouteActivity | undefined {
  const low = textIn(fields, 'low_exchange')
  const high = textIn(fields, 'high_exchange')
  if (low === undefined || high === undefined) return undefined
  return {
    route: { low, high },
    count: countIn(fields, 'alert_count'),
    avgPct: numberIn(fields, 'avg_spread_pct'),
    maxPct: numberIn(fields, 'max_spread_pct'),
  }
}

function summaryFrom(fields: Fields): ArbitrageSummary {
  const total = countIn(fields, 'total_alerts')
  const sampled = total !== undefined && total > 0
  return {
    total,
    last24h: countIn(fields, 'alerts_last_24h'),
    activeSymbols: countIn(fields, 'active_symbols'),
    mixedAvgPct: sampled ? numberIn(fields, 'avg_spread_pct') : undefined,
    mixedMaxPct: sampled ? numberIn(fields, 'max_spread_pct') : undefined,
    latestAt: momentIn(fields, 'latest_detected_at'),
  }
}

/** `GET /arbitrage/opportunities`: an object with the three lists, or the response is broken. */
export function snapshotFrom(data: unknown): ArbitrageSnapshot {
  if (!isRecord(data) || !['items', 'topSymbols', 'topRoutes'].every((name) => Array.isArray(data[name]))) {
    throw new TypeError('The arbitrage response is not an object with items, topSymbols and topRoutes.')
  }
  const breakdown = recordAt(data, 'sourceBreakdown')
  return {
    summary: summaryFrom(recordAt(data, 'summary')),
    routes: recordsIn(data, 'topRoutes').flatMap((row) => routeActivityFrom(row) ?? []),
    symbols: recordsIn(data, 'topSymbols').flatMap((row) => {
      const symbol = textIn(row, 'symbol')
      return symbol === undefined
        ? []
        : [{ symbol, count: countIn(row, 'alert_count'), maxPct: numberIn(row, 'max_spread_pct') }]
    }),
    independent: {
      enabled: flagIn(breakdown, 'independentJobEnabled'),
      count: countIn(breakdown, 'independentJobCount'),
      recent: flagIn(breakdown, 'independentJobHasRecentData'),
    },
    mainline: {
      enabled: flagIn(breakdown, 'mainlineAlertEnabled'),
      count: countIn(breakdown, 'mainlineAlertCount'),
      recent: flagIn(breakdown, 'mainlineAlertHasRecentData'),
    },
    items: recordsIn(data, 'items').flatMap((row) => opportunityFrom(row) ?? []),
  }
}

/**
 * How often opportunities came in the window: `total / hours`, per hour from one an hour up, per day
 * below. Only a whole, non-negative count is read; anything else is unknown (「—」).
 */
export function frequencyText(total: number | undefined, hours: number): string {
  if (total === undefined || hours <= 0) return '—'
  const perHour = total / hours
  return perHour >= 1 ? `${perHour.toFixed(1)} 次/h` : `${(perHour * 24).toFixed(1)} 次/天`
}
