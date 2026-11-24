/**
 * Alerts as the dashboard reads them: counts across the whole store, and the latest alerts themselves.
 * Counts are never derived from a page of alerts, nor taken from `/alerts/statistics`, which only
 * counts the last 24 hours.
 */

export type AlertSeverity = 'critical' | 'high' | 'medium' | 'low'

/** The whole store's backlog: what is still open, and how much of it is critical or high. */
export interface AlertBacklog {
  /** Alerts nobody has handled yet (not acknowledged, not resolved). */
  open: number
  /** Open alerts of critical severity. */
  critical: number
  /** Open alerts of high severity. */
  high: number
  /** Every alert in the store, whatever its state. */
  total: number
}

export interface AlertSummary {
  /** Stable across deduplication (`alertId`). */
  id: string
  type: string
  symbol: string | undefined
  severity: AlertSeverity | undefined
  triggeredAt: number | undefined
  /** The price when the alert fired. */
  price: number | undefined
  message: string
  unread: boolean
}

/**
 * The alert types a reader can narrow the list to: the backend's `AlertType` enum (crypto-common), in its order.
 * Filtering by anything else is refused by the backend.
 */
export const ALERT_TYPES = [
  'PRICE_SPIKE',
  'PRICE_DROP',
  'VOLUME_ANOMALY',
  'WHALE_TRADE',
  'ARBITRAGE_OPPORTUNITY',
  'VOLATILITY_ANOMALY',
  'MARKET_DEPTH_IMBALANCE',
  'FUNDING_RATE_ANOMALY',
  'BASIS_ANOMALY',
  'VOLATILITY_SURGE',
  'TREND_REVERSAL',
  'SUPPORT_BREAK',
  'RESISTANCE_BREAK',
  'RSI_OVERBOUGHT',
  'RSI_OVERSOLD',
  'MOMENTUM_SHIFT',
  'CEP_RULE_MATCH',
] as const

/** The alert types the backend raises (strategy rules, Flink jobs and the arbitrage monitor). */
const ALERT_TYPE_TEXT: Readonly<Record<string, string>> = {
  PRICE_SPIKE: '价格暴涨',
  PRICE_DROP: '价格暴跌',
  PRICE_ALERT: '价格预警',
  VOLUME_ANOMALY: '交易量异常',
  VOLUME_ALERT: '交易量预警',
  VOLATILITY_ANOMALY: '波动异常',
  VOLATILITY_ALERT: '波动预警',
  VOLATILITY_SURGE: '波动率激增',
  WHALE_TRADE: '巨鲸交易',
  WHALE_ALERT: '巨鲸预警',
  ARBITRAGE_OPPORTUNITY: '价差套利',
  MARKET_DEPTH_IMBALANCE: '市场深度失衡',
  FUNDING_RATE_ANOMALY: '资金费率异常',
  RSI_OVERSOLD: 'RSI 超卖',
  RSI_OVERBOUGHT: 'RSI 超买',
  TREND_REVERSAL: '趋势反转',
  SUPPORT_BREAK: '跌破支撑',
  RESISTANCE_BREAK: '突破压力',
  MOMENTUM_SHIFT: '动量变化',
  CEP_RULE_MATCH: '规则命中',
  WIDE_SPREAD: '价差过宽',
  DEPTH_DROP: '深度骤降',
  BASIS_ANOMALY: '基差异常',
}

/** A type the dashboard does not know is shown as the backend names it. */
export const alertTypeText = (type: string): string => ALERT_TYPE_TEXT[type] ?? type
