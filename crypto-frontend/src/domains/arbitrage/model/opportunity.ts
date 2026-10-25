/**
 * One arbitrage opportunity: a pair bought on the cheaper exchange and sold on the dearer one. Two
 * sources report them — the independent Flink job (gross spread, no cost model) and the main pipeline's
 * arbitrage alerts (net of the round-trip cost, with its breakdown) — and the backend merges the same
 * opportunity from both. All spreads and costs here are percentages (0.25 is 0.25%).
 */
import { normalizeSymbol } from '@/domains/market/model'
import { countIn, isRecord, momentIn, numberIn, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

/** The cost assumed when a source gives none: a 0.1% taker fee each leg and 0.05% slippage (Flink's defaults). */
const FALLBACK_COST_PCT = 0.25

export const SOURCE_TEXT: Readonly<Record<string, string>> = {
  independent_job: '独立套利作业',
  mainline_alert: '主链实时套利预警',
  merged: '多来源合并',
}

/** Buy where it is cheaper (`low`), sell where it is dearer (`high`). */
export interface Route {
  low: string
  high: string
}

interface Leg {
  exchange: string | undefined
  price: number | undefined
}

export interface Opportunity {
  /** The business key: symbol, detection time and route; a pushed copy replaces a read one. */
  key: string
  symbol: string
  route: Route | undefined
  sourceType: string
  sourceLabel: string | undefined
  /** Each source a merged opportunity came from. */
  sources: readonly { type: string; label: string | undefined }[]
  /** Whether `spreadPct` is before (GROSS) or after (NET) the round-trip cost. */
  basis: 'GROSS' | 'NET' | undefined
  spreadPct: number | undefined
  grossPct: number | undefined
  netPct: number | undefined
  costPct: number | undefined
  buyFeePct: number | undefined
  sellFeePct: number | undefined
  slippagePct: number | undefined
  /** 0–1. */
  confidence: number | undefined
  durationMs: number | undefined
  exchangeCount: number | undefined
  low: Leg
  high: Leg
  detectedAt: number | undefined
  /** Pushed while the page was open, rather than read. */
  live: boolean
  /** A pushed main-pipeline opportunity: the push carries no spread, a read brings it. */
  spreadMissing: boolean
}

export const routeText = (route: Route): string => `${route.low} -> ${route.high}`

const EXCHANGE_NAMES: Readonly<Record<string, string>> = { binance: 'Binance', okx: 'OKX', bybit: 'Bybit' }

/** An exchange as people write it: the backend's `okx` is 「OKX」; one it does not know stays as written. */
export const exchangeName = (exchange: string | undefined): string =>
  exchange === undefined ? '—' : (EXCHANGE_NAMES[exchange.toLowerCase()] ?? exchange)

const keyOf = (symbol: string, detectedAt: number | undefined, route: Route | undefined): string =>
  `${symbol}:${detectedAt === undefined ? '' : String(detectedAt)}:${route === undefined ? '' : routeText(route)}`

/** The route a row names: both exchanges, or the `A -> B` text when they are missing. */
function routeIn(fields: Fields): Route | undefined {
  const low = textIn(fields, 'low_exchange')
  const high = textIn(fields, 'high_exchange')
  if (low !== undefined && high !== undefined) return { low, high }
  const [from, to] = (textIn(fields, 'route') ?? '').split('->').map((part) => part.trim())
  return from !== undefined && from !== '' && to !== undefined && to !== '' ? { low: from, high: to } : undefined
}

const basisIn = (fields: Fields): Opportunity['basis'] => {
  const basis = textIn(fields, 'spread_basis')?.toUpperCase()
  return basis === 'GROSS' || basis === 'NET' ? basis : undefined
}

/** A row of `GET /arbitrage/opportunities`; a row without a pair is left out. */
export function opportunityFrom(fields: Fields): Opportunity | undefined {
  const raw = textIn(fields, 'symbol')
  if (raw === undefined) return undefined
  const symbol = normalizeSymbol(raw) ?? raw
  const route = routeIn(fields)
  const detectedAt = momentIn(fields, 'detected_at')
  const sourceType = textIn(fields, 'source_type') ?? 'unknown'
  const confidence = numberIn(fields, 'confidence')
  return {
    key: keyOf(symbol, detectedAt, route),
    symbol,
    route,
    sourceType,
    sourceLabel: textIn(fields, 'source_label'),
    sources: recordsIn(fields, 'sources').flatMap((source) => {
      const type = textIn(source, 'source_type')
      return type === undefined ? [] : [{ type, label: textIn(source, 'source_label') }]
    }),
    basis: basisIn(fields),
    spreadPct: numberIn(fields, 'spread_pct'),
    grossPct: numberIn(fields, 'gross_spread_pct'),
    netPct: numberIn(fields, 'net_spread_pct'),
    costPct: numberIn(fields, 'round_trip_cost_pct'),
    buyFeePct: numberIn(fields, 'buy_leg_fee_pct'),
    sellFeePct: numberIn(fields, 'sell_leg_fee_pct'),
    slippagePct: numberIn(fields, 'slippage_buffer_pct'),
    confidence: confidence !== undefined && confidence >= 0 && confidence <= 1 ? confidence : undefined,
    durationMs: countIn(fields, 'duration_ms'),
    exchangeCount: countIn(fields, 'exchange_count'),
    low: { exchange: route?.low, price: numberIn(fields, 'low_price') },
    high: { exchange: route?.high, price: numberIn(fields, 'high_price') },
    detectedAt,
    live: false,
    spreadMissing: false,
  }
}

/**
 * A pushed opportunity (`ArbitrageAlertEvent`): camelCase only, `spreadPct` a ratio (0.005 is 0.5%),
 * no cost breakdown. The independent job's spread is gross. A main-pipeline event has none: the
 * backend reads `spreadPct` from the alert, which the pipeline never writes (it writes the net and
 * gross spreads), and sends 0 — never a real value, since the pipeline only alerts on a net spread
 * above 0. Its spread is unknown until the opportunity is read. An event without a pair or a finite
 * spread is dropped.
 */
export function opportunityFromPush(message: unknown): Opportunity | undefined {
  if (!isRecord(message)) return undefined
  const raw = textIn(message, 'symbol')
  const ratio = numberIn(message, 'spreadPct')
  if (raw === undefined || ratio === undefined) return undefined
  const symbol = normalizeSymbol(raw) ?? raw
  const low = textIn(message, 'lowExchange')
  const high = textIn(message, 'highExchange')
  const route = low !== undefined && high !== undefined ? { low, high } : undefined
  const detectedAt = momentIn(message, 'detectedAt')
  const sourceType = textIn(message, 'sourceType') ?? 'independent_job'
  const spreadMissing = sourceType === 'mainline_alert' && ratio === 0
  const spreadPct = spreadMissing ? undefined : ratio * 100
  const basis = sourceType === 'mainline_alert' ? 'NET' : sourceType === 'independent_job' ? 'GROSS' : undefined
  return {
    key: keyOf(symbol, detectedAt, route),
    symbol,
    route,
    sourceType,
    sourceLabel: textIn(message, 'sourceLabel') ?? SOURCE_TEXT[sourceType],
    sources: [],
    basis,
    spreadPct,
    grossPct: undefined,
    netPct: basis === 'NET' ? spreadPct : undefined,
    costPct: undefined,
    buyFeePct: undefined,
    sellFeePct: undefined,
    slippagePct: undefined,
    confidence: undefined,
    durationMs: countIn(message, 'durationMs'),
    exchangeCount: countIn(message, 'exchangeCount'),
    low: { exchange: low, price: numberIn(message, 'lowPrice') },
    high: { exchange: high, price: numberIn(message, 'highPrice') },
    detectedAt,
    live: true,
    spreadMissing,
  }
}

/** The spread before costs: given, or the spread of a gross source. */
export function grossOf(item: Opportunity): number | undefined {
  if (item.grossPct !== undefined) return item.grossPct
  return item.basis === 'GROSS' || item.sourceType === 'independent_job' ? item.spreadPct : undefined
}

/** The round-trip cost: given, or the assumed one. */
export const costOf = (item: Opportunity): number => item.costPct ?? FALLBACK_COST_PCT

/**
 * The spread after costs. A given net spread is used as it is (a main-pipeline spread is never charged
 * twice); a gross one has the cost taken off; otherwise the reported spread stands.
 */
export function netOf(item: Opportunity): number | undefined {
  if (item.netPct !== undefined) return item.netPct
  const gross = grossOf(item)
  return gross === undefined ? item.spreadPct : gross - costOf(item)
}

/** Whether the source broke the cost down: both the gross spread and the cost are given. */
export const hasBreakdown = (item: Opportunity): boolean => item.grossPct !== undefined && item.costPct !== undefined

/** 「往返成本 = 买腿费 0.100% + 卖腿费 0.100% + 滑点 0.050%」, leaving out what is not given. */
export function costText(item: Opportunity): string {
  const parts = [
    ['买腿费', item.buyFeePct],
    ['卖腿费', item.sellFeePct],
    ['滑点', item.slippagePct],
  ] as const
  const known = parts.flatMap(([label, value]) => (value === undefined ? [] : [`${label} ${value.toFixed(3)}%`]))
  return known.length === 0 ? '往返成本' : `往返成本 = ${known.join(' + ')}`
}

/** Net spread first; unknown nets last when descending, first when ascending. */
export function byNet(direction: 'asc' | 'desc'): (a: Opportunity, b: Opportunity) => number {
  return (a, b) => {
    const left = netOf(a) ?? -Infinity
    const right = netOf(b) ?? -Infinity
    if (left === right) return 0
    return direction === 'asc' ? left - right : right - left
  }
}

/** The mean and largest net spread of the opportunities whose net is known; undefined when none is. */
export function netStats(items: readonly Opportunity[]): { mean: number; max: number } | undefined {
  const nets = items.flatMap((item) => {
    const net = netOf(item)
    return net === undefined ? [] : [net]
  })
  if (nets.length === 0) return undefined
  return { mean: nets.reduce((sum, net) => sum + net, 0) / nets.length, max: Math.max(...nets) }
}
