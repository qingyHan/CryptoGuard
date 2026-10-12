/**
 * 套利成本分解纯函数。
 *
 * 语义统一：
 * - 主链实时预警(mainline_alert) 后端已扣成本，`net_spread_pct` 为权威净价差；
 * 并附 `gross_spread_pct` / `round_trip_cost_pct` / 各腿费率（均为百分比）。
 * - 独立作业(independent_job) 的 `spread_pct` 是毛价差、无成本分解，净价差用 毛−估算成本。
 *
 * 从巨型 SFC 抽出便于单测，避免净/毛/成本三者口径在组件里被反复手算出错
 * （历史 bug：把已是净价差的 spread_pct 当毛价差再减一次费率 → 双重扣减）。
 */

/** 没有真实成本分解时的兜底往返成本（双边 taker ~0.1%*2 + 滑点），单位 %。 */
export const FALLBACK_COST_PCT = 0.25

import { parseFiniteNumber } from '@/utils/formatters'

export const numOrNull = parseFiniteNumber

/** 毛价差%：gross_spread_pct 优先；独立作业的 spread_pct 即毛价差；否则 null。 */
export function grossPctOf(row) {
  const g = numOrNull(row?.gross_spread_pct)
  if (g !== null) return g
  if (row?.spread_basis === 'GROSS' || row?.source_type === 'independent_job')
    return numOrNull(row?.spread_pct)
  return null
}

/** 往返成本%：round_trip_cost_pct 优先；否则兜底估算。 */
export function costPctOf(row) {
  const c = numOrNull(row?.round_trip_cost_pct)
  return c !== null ? c : FALLBACK_COST_PCT
}

/** 净价差%：net_spread_pct 优先；否则毛价差减已知或估算成本；最后回落 spread_pct。 */
export function netPctOf(row) {
  const n = numOrNull(row?.net_spread_pct)
  if (n !== null) return n
  const gross = grossPctOf(row)
  if (gross !== null) return gross - costPctOf(row)
  return numOrNull(row?.spread_pct)
}

export const confidenceOf = (row) => numOrNull(row?.confidence)

/** 是否具备真实成本分解（决定瀑布是否按"毛−成本=净"可信展示）。 */
export function hasCostBreakdown(row) {
  return numOrNull(row?.gross_spread_pct) !== null && numOrNull(row?.round_trip_cost_pct) !== null
}

/** 成本构成 tooltip：买/卖腿费率 + 滑点缓冲。 */
export function costTooltip(row) {
  const buy = numOrNull(row?.buy_leg_fee_pct)
  const sell = numOrNull(row?.sell_leg_fee_pct)
  const slip = numOrNull(row?.slippage_buffer_pct)
  const parts = []
  if (buy !== null) parts.push(`买腿费 ${buy.toFixed(3)}%`)
  if (sell !== null) parts.push(`卖腿费 ${sell.toFixed(3)}%`)
  if (slip !== null) parts.push(`滑点 ${slip.toFixed(3)}%`)
  return parts.length ? `往返成本 = ${parts.join(' + ')}` : '往返成本'
}

/** 已是百分比的字段：原样取 number 或 null。 */
export const pctOrNull = (v) => numOrNull(v)

/** 优先用已是百分比的 snakeVal；否则把小数比例 decimalVal（如 0.0025）转成 %(0.25)。 */
export function scaleToPct(snakeVal, decimalVal) {
  const s = numOrNull(snakeVal)
  if (s !== null) return s
  const d = numOrNull(decimalVal)
  return d !== null ? numOrNull(d * 100) : null
}
