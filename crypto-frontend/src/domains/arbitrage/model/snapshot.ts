/**
 * What `GET /arbitrage/opportunities` says about a window: the opportunities (at most `limit`), the
 * backend's summary over a larger sample, the busiest routes and pairs, and the health of each source.
 * The backend gives the average and largest spread for each basis apart (`gross_*` from the independent
 * job, `net_*` from the mainline, FR-23); a basis with no sample is null, read as unknown.
 */
import { countIn, isRecord, momentIn, numberIn, recordAt, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

import { opportunityFrom, type Opportunity, type Route } from './opportunity'

/** The average and largest spread of one basis, in percent; unknown when it had no sample. */
export interface SpreadStats {
  avgPct: number | undefined
  maxPct: number | undefined
}

interface ArbitrageSummary {
  /** Opportunities in the window (merged across sources); a count, so 0 is a measurement. */
  total: number | undefined
  last24h: number | undefined
  activeSymbols: number | undefined
  gross: SpreadStats
  net: SpreadStats
  latestAt: number | undefined
}

interface RouteActivity {
  route: Route
  count: number | undefined
  gross: SpreadStats
  net: SpreadStats
}

interface SymbolActivity {
  symbol: string
  count: number | undefined
  gross: SpreadStats
  net: SpreadStats
}

const statsIn = (fields: Fields, basis: 'gross' | 'net'): SpreadStats => ({
  avgPct: numberIn(fields, `${basis}_avg_spread_pct`),
  maxPct: numberIn(fields, `${basis}_max_spread_pct`),
})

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
    gross: statsIn(fields, 'gross'),
    net: statsIn(fields, 'net'),
  }
}

function summaryFrom(fields: Fields): ArbitrageSummary {
  return {
    total: countIn(fields, 'total_alerts'),
    last24h: countIn(fields, 'alerts_last_24h'),
    activeSymbols: countIn(fields, 'active_symbols'),
    gross: statsIn(fields, 'gross'),
    net: statsIn(fields, 'net'),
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
        : [{ symbol, count: countIn(row, 'alert_count'), gross: statsIn(row, 'gross'), net: statsIn(row, 'net') }]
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
