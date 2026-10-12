import request, { ensureAccessToken, getAccessToken } from '@/utils/request'
import { devWarn } from '@/utils/devLog'
import { parseCognitionSseFrame, streamProtocolError } from '@/utils/cognitionStreamProtocol'
import {
  parseChatSessionsResponse,
  parseCepCompileResponse,
  parseCepDryRunResponse,
  parseDeleteChatSessionResponse,
  parseReplaySandboxResponse,
  parseWhyResponse
} from '@/contracts/cognition'
import {
  normalizeAgentResponse as normalizeAgentResponseAdapter,
  normalizeStoredMessage as normalizeStoredMessageAdapter
} from '@/utils/cognitionMessageAdapter'

/*
 * Java agent 已退役，对话推理与持久化由 Python 认知 Sidecar 独占。
 * HTTP 拦截器保留后端 ApiResponse，本模块解包后交给 adapter 校验与归一化。
 * 消息归一化由 cognitionMessageAdapter 统一负责，组件无需感知后端变化：
 *   AgentResponse{sessionId,answer,steps[stepIndex,actionName,actionInput,latencyMs,...]}
 *   StoredChatMessage{messageId,role,content,steps[...],grounded,evidenceCount,dataMissingReason}
 *   →  { messageId, sessionId, sender('user'|'agent'), content, viewSpec, steps[] }
 *      step: { stepNumber, durationMs, thought, action, actionInput, observation }
 *
 * 注意：request 拦截器返回的是后端统一 ApiResponse({code,message,data})，
 * 真正的 Python 载荷在 .data 内，故先 unwrap 再归一化。
 */
/** @param {unknown} res */
const _unwrap = (res) => (res && typeof res === 'object' && 'data' in res ? res.data : res)

const EMPTY_KPI_EXTRA = '{}'

/**
 * @typedef {Error & {streamFallbackAllowed?: boolean, retryAfter?: string|null, streamError?: unknown}} CognitionStreamError
 */

/** @param {unknown} error @param {Partial<CognitionStreamError>} metadata @returns {CognitionStreamError} */
const annotateStreamError = (error, metadata = {}) => {
  const target = error instanceof Error ? error : new Error(String(error))
  Object.assign(target, metadata)
  return /** @type {CognitionStreamError} */ (target)
}

/** @param {string} value */
const parseJson = (value) => {
  try {
    return {
      ok: true,
      parsed: JSON.parse(value)
    }
  } catch {
    return {
      ok: false,
      parsed: null
    }
  }
}

/** @param {unknown} extra */
const normalizeKpiExtra = (extra) => {
  if (extra == null) {
    return {
      value: EMPTY_KPI_EXTRA,
      reason: null
    }
  }
  if (typeof extra === 'string') {
    const candidate = extra.trim()
    if (!candidate) {
      return {
        value: EMPTY_KPI_EXTRA,
        reason: null
      }
    }
    const parsed = parseJson(candidate)
    if (!parsed.ok) {
      return {
        value: EMPTY_KPI_EXTRA,
        reason: 'invalid_json_string'
      }
    }
    if (
      parsed.parsed !== null &&
      typeof parsed.parsed === 'object' &&
      !Array.isArray(parsed.parsed)
    ) {
      return {
        value: candidate,
        reason: null
      }
    }
    return {
      value: EMPTY_KPI_EXTRA,
      reason: 'non_object_json'
    }
  }
  try {
    const serialized = JSON.stringify(extra)
    if (!serialized) {
      return {
        value: EMPTY_KPI_EXTRA,
        reason: 'serialization_failed'
      }
    }
    const parsed = parseJson(serialized)
    if (
      parsed.ok &&
      parsed.parsed !== null &&
      typeof parsed.parsed === 'object' &&
      !Array.isArray(parsed.parsed)
    ) {
      return {
        value: serialized,
        reason: null
      }
    }
    return {
      value: EMPTY_KPI_EXTRA,
      reason: 'non_object_json'
    }
  } catch {
    return {
      value: EMPTY_KPI_EXTRA,
      reason: 'serialization_failed'
    }
  }
}

/**
 * 获取预警智能追因与叙事分析数据 (Why-Engine)
 *
 * @param {string|number} alertId 预警的 ID (支持 Long ID 或 UUID)
 * @returns {Promise<import('@/contracts/cognition').WhyResponse>}
 */
export const getWhyAnalysis = (alertId) => {
  if (alertId == null || String(alertId).trim() === '') {
    return Promise.reject(new Error('Why 分析请求参数无效'))
  }
  return request({
    url: `/cognition/why/${alertId}`,
    method: 'get'
  }).then(parseWhyResponse)
}

/**
 * 提交风控决策反馈
 *
 * @param {Object} feedback 反馈对象
 * @returns {Promise<import('@/contracts/http').ApiResponse<null>>}
 */
/** @param {import('@/contracts/cognition').FeedbackPayload} feedback @returns {Promise<import('@/contracts/http').ApiResponse<null>>} */
export const submitFeedback = (feedback) => {
  return request({
    url: '/cognition/feedback',
    method: 'post',
    data: feedback
  })
}

/**
 * 获取认知分析平台的 KPI 决策统计数据
 *
 * @returns {Promise<import('@/contracts/http').ApiResponse<Record<string, unknown>>>}
 */
/** @param {import('@/contracts/cognition').KpiFilters} [filters] @returns {Promise<import('@/contracts/http').ApiResponse<Record<string, unknown>>>} */
export const getKpiReport = (filters = {}) => {
  const params = {}
  if (filters.symbol) {
    params.symbol = filters.symbol
  }
  if (filters.decisionQualityOutcomeHorizonMinutes != null) {
    params.decisionQualityOutcomeHorizonMinutes = filters.decisionQualityOutcomeHorizonMinutes
  }
  if (filters.decisionQualityLookbackHours != null) {
    params.decisionQualityLookbackHours = filters.decisionQualityLookbackHours
  }
  if (filters.decisionQualityWindowAnchor) {
    params.decisionQualityWindowAnchor = filters.decisionQualityWindowAnchor
  }
  if (filters.decisionQualitySignalSource) {
    params.decisionQualitySignalSource = filters.decisionQualitySignalSource
  }
  if (filters.decisionQualityStrategyType) {
    params.decisionQualityStrategyType = filters.decisionQualityStrategyType
  }
  if (filters.decisionQualityInterval) {
    params.decisionQualityInterval = filters.decisionQualityInterval
  }
  if (filters.decisionQualityAccountId) {
    params.decisionQualityAccountId = filters.decisionQualityAccountId
  }
  if (filters.paperTradingFeedMode) {
    params.paperTradingFeedMode = filters.paperTradingFeedMode
  }
  if (filters.paperTradingSignalSource) {
    params.paperTradingSignalSource = filters.paperTradingSignalSource
  }
  if (filters.paperTradingStrategyType) {
    params.paperTradingStrategyType = filters.paperTradingStrategyType
  }
  if (filters.paperTradingInterval) {
    params.paperTradingInterval = filters.paperTradingInterval
  }
  if (filters.paperTradingAccountId) {
    params.paperTradingAccountId = filters.paperTradingAccountId
  }
  return request({
    url: '/cognition/kpi',
    method: 'get',
    ...(Object.keys(params).length > 0 ? { params } : {})
  })
}

/**
 * 上报告警 → 决策全生命周期事件埋点。
 *
 * 标准事件：
 *  - alert_view       : 用户查看了告警/WhyDrawer 打开
 *  - alert_view_duration : 用户关闭 WhyDrawer 的浏览/离开耗时，不计入人工反馈
 *  - alert_action     : 用户对告警采取行动（采纳/否决/存疑）
 *  - evidence_drilldown : 用户从证据卡片下钻到原始数据
 *
 * @param {Object} payload {eventType, alertId, symbol?, latencyMs?, extra? JSON object or JSON object string}
 * @returns {Promise<import('@/contracts/http').ApiResponse<null>|void>}
 */
/** @param {import('@/contracts/cognition').KpiEventPayload} payload @returns {Promise<import('@/contracts/http').ApiResponse<null>|void>} */
export const trackKpiEvent = (payload) => {
  const eventType = payload?.eventType == null ? '' : String(payload.eventType).trim()
  if (!eventType) {
    return Promise.resolve()
  }
  const normalizedExtra = normalizeKpiExtra(payload.extra)
  if (normalizedExtra.reason) {
    devWarn('[cognition/kpi/event] normalized extra:', {
      eventType,
      reason: normalizedExtra.reason
    })
  }
  // KPI 埋点是辅助路径，失败时不打扰用户主流程
  return request({
    url: '/cognition/kpi/event',
    method: 'post',
    data: {
      eventType,
      alertId: payload.alertId,
      symbol: payload.symbol ?? null,
      latencyMs: payload.latencyMs ?? null,
      clientTs: Date.now(),
      extra: normalizedExtra.value
    }
  })
    .then(() => undefined)
    .catch((err) => {
      // 静默失败，仅归集诊断，不打扰用户主流程
      devWarn('[cognition/kpi/event] track failed:', err && err.message)
    })
}

/**
 * 发起多轮智能对话（受限调查工作流）。
 * 转发 Python Sidecar /agent/chat（有状态：Sidecar 自动持久化会话/消息/步骤）。
 *
 * @param {Object} data { sessionId, symbol, message }
 * @param {AbortSignal} [signal] 可选中止信号，支持用户取消长时调查工作流
 * @returns {Promise<import('@/contracts/cognition').ChatMessage>} 归一化后的 agent 消息
 */
/** @param {import('@/contracts/cognition').ChatRequest} data @returns {Promise<import('@/contracts/cognition').ChatMessage>} */
/** @param {import('@/contracts/cognition').ChatRequest} data @param {AbortSignal} [signal] @returns {Promise<import('@/contracts/cognition').ChatMessage>} */
export const sendChatMessage = async (data, signal) => {
  const res = await request({
    url: '/cognition/chat',
    method: 'post',
    data,
    signal
  })
  return normalizeAgentResponseAdapter(_unwrap(res))
}

const streamBaseUrl = () => import.meta.env.VITE_API_BASE_URL || '/api'
const STREAM_TIMEOUT_MS = 120_000

/**
 * 基于 fetch 的认证 SSE 客户端。浏览器 EventSource 无法安全附加内存中的
 * Authorization 请求头，因此不能用于这条链路。
 */
/** @param {import('@/contracts/cognition').ChatRequest} data @param {import('@/contracts/cognition').StreamOptions} [options] */
export const streamChatMessage = async (data, { signal, onEvent } = {}) => {
  /** @type {Record<string, string>} */
  const headers = { 'Content-Type': 'application/json', Accept: 'text/event-stream' }
  await ensureAccessToken()
  const token = getAccessToken()
  if (token) headers.Authorization = `Bearer ${token}`

  const timeoutController = new AbortController()
  const timeoutId = setTimeout(
    () => timeoutController.abort('chat_stream_timeout'),
    STREAM_TIMEOUT_MS
  )
  let streamSignal = timeoutController.signal
  let forwardAbort
  if (signal) {
    if (typeof AbortSignal.any === 'function') {
      streamSignal = AbortSignal.any([signal, timeoutController.signal])
    } else {
      forwardAbort = () => timeoutController.abort(signal.reason)
      if (signal.aborted) forwardAbort()
      else signal.addEventListener('abort', forwardAbort, { once: true })
    }
  }

  let response
  try {
    response = await fetch(`${streamBaseUrl()}/cognition/chat/stream`, {
      method: 'POST',
      headers,
      body: JSON.stringify(data),
      signal: streamSignal
    })
  } catch (error) {
    clearTimeout(timeoutId)
    if (forwardAbort) signal?.removeEventListener('abort', forwardAbort)
    throw annotateStreamError(error, { streamFallbackAllowed: false })
  }
  if (!response.ok || !response.body) {
    clearTimeout(timeoutId)
    if (forwardAbort) signal?.removeEventListener('abort', forwardAbort)
    throw annotateStreamError(new Error(`chat_stream_failed:${response.status}`), {
      streamFallbackAllowed: response.status >= 500,
      retryAfter: response.headers?.get?.('Retry-After') ?? null
    })
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  /** @type {import('@/contracts/cognition').ChatMessage|null} */
  let finalResponse = null
  let streamedAnswer = ''
  /** @type {Record<string, unknown>|null} */
  let streamError = null
  let lastSequence = 0
  let confirmedSessionId = data.sessionId || null
  let doneReceived = false
  /** @param {string} rawFrame */
  const consumeFrame = (rawFrame) => {
    const parsed = parseCognitionSseFrame(rawFrame)
    if (!parsed) return
    const { event, envelope } = parsed
    if (envelope.sequence <= lastSequence) return
    if (envelope.sequence !== lastSequence + 1) {
      throw streamProtocolError('sequence_gap')
    }
    if (doneReceived) {
      throw streamProtocolError('event_after_done')
    }
    if (finalResponse && !['completed', 'done'].includes(event)) {
      throw streamProtocolError('event_after_final')
    }
    lastSequence = envelope.sequence
    // 已绑定的会话不可被后续事件改写；无 ID 的终止事件仍沿用当前绑定。
    if (['session', 'final', 'completed', 'done'].includes(event)) {
      const sessionId = envelope.payload?.sessionId
      if (sessionId != null) {
        if (typeof sessionId !== 'string' || !sessionId.trim() || sessionId !== sessionId.trim()) {
          throw streamProtocolError('invalid_session')
        }
        if (confirmedSessionId && sessionId !== confirmedSessionId) {
          throw streamProtocolError('session_mismatch')
        }
        confirmedSessionId = sessionId
      }
    }
    if (event === 'delta') {
      const text = envelope?.payload?.text
      if (typeof text !== 'string') {
        throw streamProtocolError('invalid_delta')
      }
      streamedAnswer += text
    }
    if (event === 'final') {
      if (
        !envelope.payload ||
        typeof envelope.payload !== 'object' ||
        Array.isArray(envelope.payload)
      ) {
        throw streamProtocolError('invalid_final')
      }
      finalResponse = normalizeAgentResponseAdapter({
        ...envelope.payload,
        answer: envelope.payload.answer ?? streamedAnswer
      })
    }
    if (event === 'error') {
      streamError = envelope?.payload || { reason: 'agent_stream_unavailable' }
    }
    if (event === 'done') {
      doneReceived = true
    }
    onEvent?.(/** @type {import('@/contracts/cognition').StreamEventType} */ (event), envelope)
  }
  let completedNormally = false
  let cancellationReason = 'chat_stream_protocol_or_transport_failure'
  try {
    let streamDone = false
    while (!streamDone) {
      const { done, value } = await reader.read()
      if (done) {
        streamDone = true
        continue
      }
      buffer += decoder.decode(value, { stream: true }).replace(/\r/g, '')
      let boundary
      while ((boundary = buffer.indexOf('\n\n')) >= 0) {
        const frame = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        consumeFrame(frame)
      }
    }
    buffer += decoder.decode().replace(/\r/g, '')
    if (buffer.trim()) {
      consumeFrame(buffer)
    }
    if (!doneReceived) {
      throw streamProtocolError('missing_done')
    }
    if (streamError) {
      const reason = String(/** @type {{reason?: unknown}} */ (streamError).reason ?? 'unknown')
      throw annotateStreamError(new Error(`chat_stream_error:${reason}`), {
        streamError,
        streamFallbackAllowed: false
      })
    }
    if (!finalResponse) {
      throw streamProtocolError('missing_final')
    }
    completedNormally = true
    return finalResponse
  } catch (error) {
    // 一旦收到 HTTP 200，服务端是否已经 claim/执行 turn 就无法从传输错误判断。
    // 禁止自动发起同 requestId 的 JSON 调用，避免并行执行或以 409 覆盖原结果。
    const annotatedError = annotateStreamError(error, { streamFallbackAllowed: false })
    cancellationReason = annotatedError.message || cancellationReason
    throw annotatedError
  } finally {
    if (!completedNormally) {
      try {
        await reader.cancel(streamSignal.aborted ? 'chat_stream_aborted' : cancellationReason)
      } catch {
        // 保留原始流错误；取消失败只影响资源回收诊断。
      }
    }
    reader.releaseLock()
    clearTimeout(timeoutId)
    if (forwardAbort) signal?.removeEventListener('abort', forwardAbort)
  }
}

/**
 * 获取用户多轮历史会话列表。
 * Python ChatSession: { sessionId, symbol, title, createdAt, updatedAt, messageCount }
 *
 * @returns {Promise<import('@/contracts/cognition').ChatSession[]>}
 */
export const listChatSessions = async () => {
  const res = await request({
    url: '/cognition/chat/sessions',
    method: 'get'
  })
  return parseChatSessionsResponse(res)
}

/**
 * 获取指定会话的历史对话详情（归一化为前端 message 模型）。
 *
 * @param {string} sessionId 会话 ID
 * @returns {Promise<import('@/contracts/cognition').ChatMessage[]>}
 */
export const getChatSessionMessages = async (sessionId) => {
  const res = await request({
    url: `/cognition/chat/sessions/${encodeURIComponent(sessionId)}/messages`,
    method: 'get'
  })
  const data = _unwrap(res)
  if (data == null) return []
  if (!Array.isArray(data)) throw new Error('会话消息响应格式无效')
  return data.map(normalizeStoredMessageAdapter)
}

/**
 * 删除指定会话及其关联的所有消息与步骤。
 *
 * @param {string} sessionId 会话 ID
 * @returns {Promise<import('@/contracts/cognition').DeleteChatSessionResponse>}
 */
/** @param {string} sessionId @returns {Promise<import('@/contracts/cognition').DeleteChatSessionResponse>} */
export const deleteChatSession = (sessionId) => {
  return request({
    url: `/cognition/chat/sessions/${encodeURIComponent(sessionId)}`,
    method: 'delete'
  }).then(parseDeleteChatSessionResponse)
}

/**
 * 自然语言规则编译接口：将自然语言编译为 Flink CEP JSON
 *
 * @param {Object} data { symbol, rule }
 * @returns {Promise<string>}
 */
/** @param {import('@/contracts/cognition').CepCompileRequest} data @param {AbortSignal} [signal] */
export const compileCepRule = (data, signal) => {
  if (
    !data ||
    (data.symbol != null && (typeof data.symbol !== 'string' || data.symbol.length > 64)) ||
    typeof data.rule !== 'string' ||
    !data.rule.trim() ||
    data.rule.length > 4000
  ) {
    return Promise.reject(new Error('CEP 编译请求参数无效'))
  }
  return request({
    url: '/cognition/cep/compile',
    method: 'post',
    data,
    signal
  }).then(parseCepCompileResponse)
}

/**
 * 使用最多 30 天可观测 K 线执行受限的 1–2 步确定性 CEP 近似评估。
 *
 * @param {Object} data { compiledRuleJson }
 * @returns {Promise<Record<string, unknown>>}
 */
/** @param {import('@/contracts/cognition').CepDryRunRequest} data @param {AbortSignal} [signal] */
export const dryRunCepRule = (data, signal) => {
  if (
    !data ||
    typeof data.compiledRuleJson !== 'string' ||
    !data.compiledRuleJson.trim() ||
    data.compiledRuleJson.length > 64000
  ) {
    return Promise.reject(new Error('CEP 近似评估请求参数无效'))
  }
  return request({
    url: '/cognition/cep/dryrun',
    method: 'post',
    data,
    signal
  }).then(parseCepDryRunResponse)
}

/**
 * What-If 反事实模拟沙箱接口：模拟排除指定鲸鱼大单时价格与 RSI 的双轨对比
 *
 * @param {Object} data { symbol, targetTime, excludeWhaleTxHash }
 * @returns {Promise<Record<string, unknown>>}
 */
/** @param {import('@/contracts/cognition').ReplaySandboxRequest} data @param {AbortSignal} [signal] */
export const replaySandbox = (data, signal) => {
  if (
    !data ||
    typeof data.symbol !== 'string' ||
    !data.symbol.trim() ||
    data.symbol.length > 64 ||
    typeof data.targetTime !== 'string' ||
    !data.targetTime.trim() ||
    data.targetTime.length > 64 ||
    typeof data.excludeWhaleTxHash !== 'string' ||
    !data.excludeWhaleTxHash.trim() ||
    data.excludeWhaleTxHash.length > 256
  ) {
    return Promise.reject(new Error('反事实回放请求参数无效'))
  }
  return request({
    url: '/cognition/sandbox/replay',
    method: 'post',
    data,
    signal
  }).then(parseReplaySandboxResponse)
}
