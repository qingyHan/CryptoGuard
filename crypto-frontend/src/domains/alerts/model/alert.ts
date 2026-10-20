/**
 * Alerts as the dashboard reads them: counts across the whole store (`/alerts/statistics`), and the
 * latest alerts themselves. Counts are never derived from a page of alerts.
 */

export type AlertSeverity = 'critical' | 'high' | 'medium' | 'low'

export interface AlertStatistics {
  /** Alerts nobody has handled yet (not acknowledged, not resolved). */
  open: number
  critical: number
  high: number
  unread: number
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

/** The alert types the backend raises (strategy rules, Flink jobs and the arbitrage monitor). */
const ALERT_TYPE_TEXT: Readonly<Record<string, string>> = {
  PRICE_SPIKE: '价格暴涨',
  PRICE_DROP: '价格暴跌',
  PRICE_ALERT: '价格预警',
  VOLUME_ANOMALY: '交易量异常',
  VOLUME_ALERT: '交易量预警',
  VOLATILITY_ANOMALY: '波动异常',
  VOLATILITY_ALERT: '波动预警',
  WHALE_TRADE: '巨鲸交易',
  WHALE_ALERT: '巨鲸预警',
  RSI_OVERSOLD: 'RSI 超卖',
  RSI_OVERBOUGHT: 'RSI 超买',
  WIDE_SPREAD: '价差过宽',
  DEPTH_DROP: '深度骤降',
  BASIS_ANOMALY: '基差异常',
}

/** A type the dashboard does not know is shown as the backend names it. */
export const alertTypeText = (type: string): string => ALERT_TYPE_TEXT[type] ?? type
