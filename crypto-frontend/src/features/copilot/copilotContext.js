import { normalizeSymbol } from '@/utils/formatters'

export const COPILOT_CONTEXT_KIND = Object.freeze({
  GENERAL: 'GENERAL',
  ALERT: 'ALERT',
  MARKET: 'MARKET',
  ARBITRAGE: 'ARBITRAGE',
  DATA_QUALITY: 'DATA_QUALITY',
  OPERATIONS: 'OPERATIONS',
  ANALYSIS: 'ANALYSIS'
})

const CONTEXT_KINDS = new Set(Object.values(COPILOT_CONTEXT_KIND))

const textOrEmpty = (value) => String(value ?? '').trim()

const normalizeEvidenceNodeIds = (value) => {
  const values = Array.isArray(value) ? value : textOrEmpty(value).split(',')
  return [...new Set(values.map(textOrEmpty).filter(Boolean))].slice(0, 20)
}

/**
 * 规范化智能研判入口上下文。
 * 路由只负责携带稳定标识；initialMessage 属于一次性启动指令，不进入 URL。
 */
export const normalizeCopilotContext = (value = {}) => {
  const kind = textOrEmpty(value.kind).toUpperCase()
  const numericTimestamp = Number(value.timestamp)
  const parsedTimestamp = Date.parse(value.timestamp)
  const timestamp = Number.isFinite(numericTimestamp) ? numericTimestamp : parsedTimestamp

  return Object.freeze({
    kind: CONTEXT_KINDS.has(kind) ? kind : COPILOT_CONTEXT_KIND.GENERAL,
    symbol: normalizeSymbol(value.symbol) || 'BTC-USDT',
    alertId: textOrEmpty(value.alertId),
    timestamp: Number.isFinite(timestamp) && timestamp > 0 ? timestamp : null,
    evidenceNodeIds: normalizeEvidenceNodeIds(value.evidenceNodeIds),
    sourceRoute: textOrEmpty(value.sourceRoute),
    label: textOrEmpty(value.label),
    initialMessage: textOrEmpty(value.initialMessage)
  })
}

export const copilotContextToQuery = (value) => {
  const context = normalizeCopilotContext(value)
  const query = {
    context: context.kind,
    symbol: context.symbol
  }
  if (context.alertId) query.alertId = context.alertId
  if (context.timestamp) query.at = String(context.timestamp)
  if (context.evidenceNodeIds.length) query.evidence = context.evidenceNodeIds.join(',')
  if (context.sourceRoute) query.from = context.sourceRoute
  return query
}

export const copilotContextFromQuery = (query = {}) =>
  normalizeCopilotContext({
    kind: query.context,
    symbol: query.symbol,
    alertId: query.alertId,
    timestamp: query.at,
    evidenceNodeIds: query.evidence,
    sourceRoute: query.from
  })
