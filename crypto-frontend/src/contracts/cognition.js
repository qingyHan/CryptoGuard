import { normalizeSymbol, parseFiniteNumber } from '@/utils/formatters'
import { parseDateTime } from '@/utils/datetime'

/** @typedef {{stepNumber: number, durationMs: number, thought: string, action: string, actionInput: string, observation: string}} AgentStep */
/** @typedef {{messageId: string, sessionId?: string, sender: 'user'|'agent'|'system', mode?: string, content: string, viewSpec?: Record<string, unknown>|string|null, steps: AgentStep[], createdAt?: string, isTemplateFallback?: boolean, fallbackReason?: string|null, grounded?: boolean, evidenceCount?: number, dataMissingReason?: string|null, correlationId?: string|null, tokensIn?: number, tokensOut?: number, totalTokens?: number, totalLatencyMs?: number, truncated?: boolean}} ChatMessage */
/** @typedef {{sessionId: string, symbol?: string, title?: string, createdAt?: string, updatedAt?: string, messageCount?: number}} ChatSession */
/** @typedef {{deleted: boolean, sessionId: string}} DeleteChatSessionResponse */
/** @typedef {{sessionId?: string, symbol: string, message: string, requestId?: string}} ChatRequest */
/** @typedef {{claim: string, evidenceIds?: string[], confidence: number}} WhyDriver */
/** @typedef {{claim: string, evidenceIds?: string[]}} WhyCounterEvidence */
/** @typedef {{caseId?: string, postOutcomePct?: number|null, outcomeStatus?: string, similarity: number}} WhyAnalogy */
/** @typedef {{graphId?: string, nodeId: string, nodeType?: string|Record<string, unknown>, payload?: string|Record<string, unknown>|null, relevanceScore?: number, provenance?: string|Record<string, unknown>, createdAt?: string}} EvidenceNode */
/** @typedef {{summary?: string, drivers?: WhyDriver[], counterEvidence?: WhyCounterEvidence[], analogies?: WhyAnalogy[], nodes?: EvidenceNode[], model?: string, executionPath?: string, degradedReason?: string, tokensIn?: number, tokensOut?: number, latencyMs?: number, correlationId?: string}} WhyResponse */
/** @typedef {{eventType: string, alertId?: string|number, symbol?: string, latencyMs?: number, extra?: unknown}} KpiEventPayload */
/** @typedef {{symbol?: string, decisionQualityOutcomeHorizonMinutes?: number, decisionQualityLookbackHours?: number, decisionQualityWindowAnchor?: string, decisionQualitySignalSource?: string, decisionQualityStrategyType?: string, decisionQualityInterval?: string, decisionQualityAccountId?: string, paperTradingFeedMode?: string, paperTradingSignalSource?: string, paperTradingStrategyType?: string, paperTradingInterval?: string, paperTradingAccountId?: string}} KpiFilters */
/** @typedef {{alertId?: string|number, [key: string]: unknown}} FeedbackPayload */
/** @typedef {{symbol?: string|null, rule: string}} CepCompileRequest */
/** @typedef {{compiledRuleJson: string}} CepDryRunRequest */
/** @typedef {{symbol: string, targetTime: string, excludeWhaleTxHash: string}} ReplaySandboxRequest */
/** @typedef {'accepted'|'session'|'stage'|'step'|'tool_status'|'evidence'|'delta'|'final'|'completed'|'failed'|'cancelled'|'error'|'done'} StreamEventType */
/** @typedef {{version: 1, sequence: number, event: StreamEventType, payload?: Record<string, unknown>}} StreamEnvelope */
/** @typedef {{signal?: AbortSignal, onEvent?: (event: StreamEventType, envelope: StreamEnvelope) => void}} StreamOptions */
/** @typedef {{streamFallbackAllowed?: boolean, retryAfter?: string|null, streamError?: Record<string, unknown>}} StreamErrorMetadata */

export {}

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

/**
 * 案例检索分数来自载荷中的 L2 距离映射，不能用节点重要程度替代，也不是胜率。
 * @param {unknown} payload
 * @returns {number|null}
 */
export function parseCaseSimilarity(payload) {
  const value = isRecord(payload) ? parseFiniteNumber(payload.similarity) : null
  return value !== null && value >= 0 && value <= 1 ? value : null
}

/**
 * 案例库收益字段为比例，显示时才乘以 100；旧叙事字段必须明确已结算才可读取。
 * @param {unknown} payload
 * @returns {{value: number|null, label: string}}
 */
export function parseCaseOutcome(payload) {
  const data = isRecord(payload) ? payload : {}
  const status = String(
    data.outcomeStatus ?? data.outcome_status ?? data.status ?? ''
  ).toUpperCase()
  const pending = ['WAITING_DATA', 'PENDING'].includes(status)
  const unavailable = ['UNAVAILABLE', 'FAILED'].includes(status)
  const canonical = Object.hasOwn(data, 'post_return_30m')
  const raw = canonical
    ? data.post_return_30m
    : status === 'MATURED'
      ? (data.postOutcomePct ?? data.post_outcome_pct)
      : null
  const value = parseFiniteNumber(raw)
  // 未加杠杆的价格收益不能小于 -100%；正收益没有 100% 上限。
  return {
    value: !pending && !unavailable && value !== null && value >= -1 ? value : null,
    label: pending ? '待结算' : unavailable ? '不可用' : '结果缺失'
  }
}

/** @param {EvidenceNode} node @returns {unknown} */
const evidencePayload = (node) => {
  try {
    return typeof node.payload === 'string' ? JSON.parse(node.payload) : node.payload
  } catch {
    return null
  }
}

/**
 * 下钻必须使用证据坐标；历史案例可能跨交易对，禁止借用当前告警交易对。
 * @param {EvidenceNode} node
 * @param {string} [alertSymbol]
 * @returns {{symbol: string, timestamp: number}|null}
 */
export function parseEvidenceMarketLocation(node, alertSymbol = '') {
  const timestamp = parseEvidenceTime(node).start
  if (timestamp === null) return null
  const payload = evidencePayload(node)
  const records = Array.isArray(payload) ? payload : [payload]
  const symbols = records.map((record) => {
    if (!isRecord(record)) return ''
    const raw = record.symbol ?? record.s ?? record.stdSymbol
    if (raw !== undefined && raw !== null)
      return typeof raw === 'string' ? normalizeSymbol(raw) : ''
    return node.nodeType === 'CASE_HISTORY' ? '' : normalizeSymbol(alertSymbol)
  })
  if (!symbols.length || symbols.some((symbol) => !symbol || symbol !== symbols[0])) return null
  return { symbol: symbols[0], timestamp }
}

/**
 * 依据各数据源的字段合同读取业务时间；构图、接收和查询时间都不能冒充事件时间。
 * 集合中任一记录缺少时间时，不把局部范围宣称为完整范围。
 * @param {EvidenceNode} node
 * @returns {{start: number|null, end: number|null, label: string}}
 */
export function parseEvidenceTime(node) {
  const unknown = { start: null, end: null, label: '业务时间未知' }
  const payload = evidencePayload(node)
  /** @type {Record<string, [string, string, boolean]>} */
  const fields = {
    MARKET_EVENT: ['triggerTime', '事件时间', false],
    CASE_HISTORY: ['trigger_time', '历史案例触发时间', false],
    MODEL_PREDICTION: ['ts', '模型记录时间', false],
    FEATURE: ['ts', '特征时间', false],
    ORDERBOOK_SNAPSHOT: ['observedAt', '盘口观测时间', false],
    KLINE_SNAPSHOT: ['openTime', 'K 线开盘时间范围', true],
    TRADE_BURST: ['T', '成交时间范围', true],
    ON_CHAIN_EVENT: ['blockTime', '区块时间范围', true],
    PRICE_ANOMALY: ['timestamp', '异常事件时间范围', true]
  }
  const spec = fields[String(node.nodeType)]
  if (!spec) return unknown
  const [field, label, multiple] = spec
  const records = multiple ? payload : [payload]
  if (!Array.isArray(records) || records.length === 0) return unknown
  const times = records.map((record) =>
    isRecord(record) ? (parseDateTime(record[String(field)])?.getTime() ?? null) : null
  )
  if (times.some((time) => time === null)) return unknown
  const validTimes = /** @type {number[]} */ (times)
  return { start: Math.min(...validTimes), end: Math.max(...validTimes), label: String(label) }
}

/**
 * 规范事实字段优先；旧消息只保留明确模型身份，不把 direction/confidence 改造成当前信号和分数。
 * @param {unknown} payload
 */
export function parseModelPredictionEvidence(payload) {
  const data = isRecord(payload) ? payload : {}
  const name = data.model_name ?? data.modelName
  const signal = typeof data.signal === 'string' ? data.signal.toUpperCase() : ''
  const direction = {
    BUY: { label: '看涨 (BUY)', tone: 'up', icon: '▲' },
    SELL: { label: '看跌 (SELL)', tone: 'down', icon: '▼' },
    HOLD: { label: '观望 (HOLD)', tone: 'neutral', icon: '—' }
  }[signal] ?? { label: '方向未知', tone: 'neutral', icon: '?' }
  const score = parseFiniteNumber(data.score)
  const scoreSemantics = data.score_semantics ?? data.scoreSemantics
  return {
    modelName: typeof name === 'string' && name.trim() ? name.trim() : '模型身份未提供',
    ...direction,
    scoreText: score !== null && score >= 0 && score <= 1 ? score.toFixed(6) : '—',
    scoreDescription:
      scoreSemantics === 'uncalibrated_direction_score'
        ? '未校准方向分数，不是胜率'
        : '分数语义未声明，不解释为概率',
    observedAt: typeof data.ts === 'string' ? data.ts : null,
    modelVersion:
      typeof data.model_version === 'string' && data.model_version ? data.model_version : '未提供'
  }
}

/** @param {unknown} response @param {string} message @returns {unknown} */
const unwrap = (response, message) => {
  if (!isRecord(response)) throw new Error(message)
  if ('code' in response && response.code !== 200) {
    throw Object.assign(new Error(message), { status: response.code })
  }
  return 'data' in response ? response.data : response
}

/** @param {unknown} response @returns {ChatSession[]} */
export function parseChatSessionsResponse(response) {
  const data = unwrap(response, '会话列表响应格式无效')
  if (data == null) return []
  if (
    !Array.isArray(data) ||
    data.some((item) => !isRecord(item) || typeof item.sessionId !== 'string')
  ) {
    throw new Error('会话列表响应格式无效')
  }
  return /** @type {ChatSession[]} */ (data)
}

/** @param {unknown} response @returns {DeleteChatSessionResponse} */
export function parseDeleteChatSessionResponse(response) {
  const data = unwrap(response, '会话删除响应格式无效')
  if (!isRecord(data) || typeof data.deleted !== 'boolean' || typeof data.sessionId !== 'string') {
    throw new Error('会话删除响应格式无效')
  }
  return /** @type {DeleteChatSessionResponse} */ (data)
}

/** @param {unknown} response @returns {WhyResponse} */
export function parseWhyResponse(response) {
  const data = unwrap(response, 'Why 分析响应格式无效')
  if (
    !isRecord(data) ||
    typeof data.summary !== 'string' ||
    !Array.isArray(data.drivers) ||
    !Array.isArray(data.counterEvidence ?? data.counter_evidence) ||
    !Array.isArray(data.analogies)
  ) {
    throw new Error('Why 分析响应格式无效')
  }
  const evidence = /** @type {unknown[]} */ (data.counterEvidence ?? data.counter_evidence)
  if (
    data.drivers.some((item) => !isRecord(item) || typeof item.claim !== 'string') ||
    evidence.some(
      (/** @type {unknown} */ item) => !isRecord(item) || typeof item.claim !== 'string'
    ) ||
    data.analogies.some((item) => !isRecord(item) || typeof item.similarity !== 'number')
  ) {
    throw new Error('Why 分析响应格式无效')
  }
  const normalized = {
    ...data,
    counterEvidence: evidence,
    executionPath: data.executionPath ?? data.execution_path,
    degradedReason: data.degradedReason ?? data.degraded_reason,
    tokensIn: data.tokensIn ?? data.tokens_in,
    tokensOut: data.tokensOut ?? data.tokens_out,
    latencyMs: data.latencyMs ?? data.latency_ms,
    correlationId: data.correlationId ?? data.correlation_id
  }
  return /** @type {WhyResponse} */ (normalized)
}

/** @param {unknown} response @returns {string} */
export function parseCepCompileResponse(response) {
  const data = unwrap(response, 'CEP 编译响应格式无效')
  if (typeof data !== 'string' || data.trim() === '') throw new Error('CEP 编译响应格式无效')
  return data
}

/** @param {unknown} response @returns {Record<string, unknown>} */
export function parseCepDryRunResponse(response) {
  const data = unwrap(response, 'CEP 近似评估响应格式无效')
  if (!isRecord(data) || typeof data.status !== 'string' || !Array.isArray(data.matchedTimes)) {
    throw new Error('CEP 近似评估响应格式无效')
  }
  if (data.matchedTimes.some((item) => typeof item !== 'string')) {
    throw new Error('CEP 近似评估响应格式无效')
  }
  return data
}

/** @param {unknown} response @returns {Record<string, unknown>} */
export function parseReplaySandboxResponse(response) {
  const data = unwrap(response, '反事实回放响应格式无效')
  if (
    !isRecord(data) ||
    typeof data.symbol !== 'string' ||
    typeof data.targetTime !== 'string' ||
    !Array.isArray(data.timestamps) ||
    !Array.isArray(data.realPrices) ||
    !Array.isArray(data.counterfactualPrices) ||
    !Array.isArray(data.realRsi) ||
    !Array.isArray(data.counterfactualRsi) ||
    typeof data.narrative !== 'string' ||
    typeof data.causalClaim !== 'boolean'
  ) {
    throw new Error('反事实回放响应格式无效')
  }
  const timestamps = data.timestamps
  if (
    timestamps.some((item) => typeof item !== 'string') ||
    [data.realPrices, data.counterfactualPrices, data.realRsi, data.counterfactualRsi].some(
      (series) =>
        series.length !== timestamps.length ||
        series.some((item) => typeof item !== 'number' || !Number.isFinite(item))
    )
  ) {
    throw new Error('反事实回放响应格式无效')
  }
  return data
}
