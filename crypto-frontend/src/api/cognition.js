import request, { ensureAccessToken, getAccessToken } from '@/utils/request'
import { devWarn } from '@/utils/devLog'

/*
 * Java agent 已退役，对话推理与持久化由 Python 认知 Sidecar 独占。
 * http 拦截器已解包后端 ApiResponse → 直接得到 Python 载荷（camelCase）。
 * 以下归一化层把 Python 契约映射为前端内部 message 模型，组件无需感知后端变化：
 *   AgentResponse{sessionId,answer,steps[stepIndex,actionName,actionInput,latencyMs,...]}
 *   StoredChatMessage{messageId,role,content,steps[...],grounded,evidenceCount,dataMissingReason}
 *   →  { messageId, sessionId, sender('user'|'agent'), content, viewSpec, steps[] }
 *      step: { stepNumber, durationMs, thought, action, actionInput, observation }
 *
 * 注意：request 拦截器返回的是后端统一 ApiResponse({code,message,data})，
 * 真正的 Python 载荷在 .data 内，故先 unwrap 再归一化。
 */
const _unwrap = (res) => (res && res.data !== undefined ? res.data : res)

const _stringify = (v) => {
  if (v == null) return ''
  return typeof v === 'string' ? v : JSON.stringify(v)
}

const normalizeStep = (s, idx) => ({
  stepNumber: s.stepIndex ?? idx + 1,
  durationMs: s.latencyMs ?? 0,
  thought: s.thought ?? '',
  action: s.actionName ?? '',
  actionInput: _stringify(s.actionInput),
  observation: _stringify(s.observation)
})

const roleToSender = (role) =>
  role === 'assistant' ? 'agent' : role === 'user' ? 'user' : 'system'

const EMPTY_KPI_EXTRA = '{}'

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

// viewSpec：后端工作流从项目证据合成的动态视图规格({type,title,data})。
// DynamicViewRenderer 接受对象或字符串，直接透传即可（无证据时为 null，前端优雅跳过）。
const normalizeAgentResponse = (resp) => ({
  messageId: `agent-${Date.now()}`,
  sessionId: resp?.sessionId,
  sender: 'agent',
  mode: resp?.mode ?? 'agent',
  content: resp?.answer ?? '',
  viewSpec: resp?.viewSpec ?? null,
  steps: (resp?.steps ?? []).map(normalizeStep),
  createdAt: new Date().toISOString(),
  isTemplateFallback: resp?.isTemplateFallback ?? false,
  fallbackReason: resp?.fallbackReason ?? null,
  grounded: resp?.grounded ?? false,
  evidenceCount: resp?.evidenceCount ?? 0,
  dataMissingReason: resp?.dataMissingReason ?? null
})

const normalizeStoredMessage = (m) => ({
  messageId: m.messageId,
  sessionId: m.sessionId,
  sender: roleToSender(m.role),
  mode: m.mode ?? undefined,
  content: m.content ?? '',
  viewSpec: m.viewSpec ?? null,
  steps: (m.steps ?? []).map(normalizeStep),
  createdAt: m.createdAt,
  grounded: m.grounded ?? undefined,
  evidenceCount: m.evidenceCount ?? undefined,
  dataMissingReason: m.dataMissingReason ?? null
})

/**
 * 获取预警智能追因与叙事分析数据 (Why-Engine)
 *
 * @param {string|number} alertId 预警的 ID (支持 Long ID 或 UUID)
 * @returns {Promise<ApiResponse<WhyResponse>>}
 */
export const getWhyAnalysis = (alertId) => {
  return request({
    url: `/cognition/why/${alertId}`,
    method: 'get'
  })
}

/**
 * 提交风控决策反馈
 *
 * @param {Object} feedback 反馈对象
 * @returns {Promise<ApiResponse<void>>}
 */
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
 * @returns {Promise<ApiResponse<Object>>}
 */
export const getKpiReport = (filters = {}) => {
  const params = {}
  if (filters.symbol) {
    params.symbol = filters.symbol
  }
  if (filters.decisionQualityOutcomeHorizonMinutes) {
    params.decisionQualityOutcomeHorizonMinutes = filters.decisionQualityOutcomeHorizonMinutes
  }
  if (filters.decisionQualityLookbackHours) {
    params.decisionQualityLookbackHours = filters.decisionQualityLookbackHours
  }
  if (filters.decisionQualityWindowAnchor) {
    params.decisionQualityWindowAnchor = filters.decisionQualityWindowAnchor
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
 * @returns {Promise<ApiResponse<void>>}
 */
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
  }).catch((err) => {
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
 * @returns {Promise<Object>} 归一化后的 agent 消息 { messageId, sessionId, sender, content, steps[] }
 */
export const sendChatMessage = async (data, signal) => {
  const res = await request({
    url: '/cognition/chat',
    method: 'post',
    data,
    signal
  })
  return normalizeAgentResponse(_unwrap(res))
}

const streamBaseUrl = () => import.meta.env.VITE_API_BASE_URL || '/api'

const STREAM_EVENT_TYPES = new Set([
  'accepted',
  'session',
  'stage',
  'step',
  'tool_status',
  'evidence',
  'delta',
  'final',
  'completed',
  'failed',
  'cancelled',
  'error',
  'done'
])

const streamProtocolError = (reason) => {
  const error = new Error(`chat_stream_protocol_error:${reason}`)
  error.streamFallbackAllowed = false
  return error
}

const markTransportFallback = (error) => {
  if (error && typeof error === 'object') {
    error.streamFallbackAllowed = true
  }
  return error
}

const parseSseFrame = (rawFrame) => {
  const frame = rawFrame.replace(/\r/g, '')
  const lines = frame.split('\n')
  const meaningfulLines = lines.filter((line) => line.trim() && !line.startsWith(':'))
  if (meaningfulLines.length === 0) return null
  const event = frame.match(/^event:\s*(.+)$/m)?.[1]?.trim()
  const dataLines = lines
    .filter((line) => line.startsWith('data:'))
    .map((line) => line.slice(5).trimStart())
  if (!event || dataLines.length === 0) {
    throw streamProtocolError('invalid_frame')
  }
  if (!STREAM_EVENT_TYPES.has(event)) {
    throw streamProtocolError('unsupported_event')
  }
  const envelope = JSON.parse(dataLines.join('\n'))
  if (
    envelope?.version !== 1 ||
    envelope?.event !== event ||
    !Number.isInteger(envelope?.sequence) ||
    envelope.sequence < 1
  ) {
    throw streamProtocolError('invalid_envelope')
  }
  return { event, envelope }
}

/**
 * Authenticated fetch-based SSE consumer. Browser EventSource is intentionally not used
 * because it cannot attach the in-memory Authorization header safely.
 */
export const streamChatMessage = async (data, { signal, onEvent } = {}) => {
  const headers = { 'Content-Type': 'application/json', Accept: 'text/event-stream' }
  await ensureAccessToken()
  const token = getAccessToken()
  if (token) headers.Authorization = `Bearer ${token}`

  let response
  try {
    response = await fetch(`${streamBaseUrl()}/cognition/chat/stream`, {
      method: 'POST',
      headers,
      body: JSON.stringify(data),
      signal
    })
  } catch (error) {
    throw markTransportFallback(error)
  }
  if (!response.ok || !response.body) {
    const error = new Error(`chat_stream_failed:${response.status}`)
    error.streamFallbackAllowed = response.status >= 500
    error.retryAfter = response.headers?.get?.('Retry-After') ?? null
    throw error
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let finalResponse = null
  let streamedAnswer = ''
  let streamError = null
  let lastSequence = 0
  let doneReceived = false
  const consumeFrame = (rawFrame) => {
    const parsed = parseSseFrame(rawFrame)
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
    if (event === 'delta') {
      const text = envelope?.payload?.text
      if (typeof text !== 'string') {
        throw streamProtocolError('invalid_delta')
      }
      streamedAnswer += text
    }
    if (event === 'final' && envelope?.payload) {
      finalResponse = normalizeAgentResponse({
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
    onEvent?.(event, envelope)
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
      const error = new Error(`chat_stream_error:${streamError.reason || 'unknown'}`)
      error.streamError = streamError
      error.streamFallbackAllowed = false
      throw error
    }
    if (!finalResponse) {
      throw streamProtocolError('missing_final')
    }
    completedNormally = true
    return finalResponse
  } catch (error) {
    if (
      error &&
      typeof error === 'object' &&
      lastSequence === 0 &&
      (error?.message === 'chat_stream_protocol_error:missing_done' ||
        (error?.streamFallbackAllowed === undefined && error?.name !== 'AbortError'))
    ) {
      error.streamFallbackAllowed = true
    } else if (error && typeof error === 'object' && error.streamFallbackAllowed === undefined) {
      error.streamFallbackAllowed = false
    }
    cancellationReason = error?.message || cancellationReason
    throw error
  } finally {
    if (!completedNormally) {
      try {
        await reader.cancel(signal?.aborted ? 'chat_stream_aborted' : cancellationReason)
      } catch {
        // 保留原始流错误；取消失败只影响资源回收诊断。
      }
    }
    reader.releaseLock()
  }
}

/**
 * 获取用户多轮历史会话列表。
 * Python ChatSession: { sessionId, symbol, title, createdAt, updatedAt, messageCount }
 *
 * @returns {Promise<Array>}
 */
export const listChatSessions = async () => {
  const res = await request({
    url: '/cognition/chat/sessions',
    method: 'get'
  })
  return _unwrap(res) ?? []
}

/**
 * 获取指定会话的历史对话详情（归一化为前端 message 模型）。
 *
 * @param {string} sessionId 会话 ID
 * @returns {Promise<Array>}
 */
export const getChatSessionMessages = async (sessionId) => {
  const res = await request({
    url: `/cognition/chat/sessions/${encodeURIComponent(sessionId)}/messages`,
    method: 'get'
  })
  return (_unwrap(res) ?? []).map(normalizeStoredMessage)
}

/**
 * 删除指定会话及其关联的所有消息与步骤。
 *
 * @param {string} sessionId 会话 ID
 * @returns {Promise<Object>} { deleted, sessionId }
 */
export const deleteChatSession = (sessionId) => {
  return request({
    url: `/cognition/chat/sessions/${encodeURIComponent(sessionId)}`,
    method: 'delete'
  })
}

/**
 * 自然语言规则编译接口：将自然语言编译为 Flink CEP JSON
 *
 * @param {Object} data { symbol, rule }
 * @returns {Promise<ApiResponse<string>>}
 */
export const compileCepRule = (data) => {
  return request({
    url: '/cognition/cep/compile',
    method: 'post',
    data
  })
}

/**
 * 使用最多 30 天可观测 K 线执行受限的 1–2 步确定性 CEP 近似评估。
 *
 * @param {Object} data { compiledRuleJson }
 * @returns {Promise<ApiResponse<Object>>}
 */
export const dryRunCepRule = (data) => {
  return request({
    url: '/cognition/cep/dryrun',
    method: 'post',
    data
  })
}

/**
 * What-If 反事实模拟沙箱接口：模拟排除指定鲸鱼大单时价格与 RSI 的双轨对比
 *
 * @param {Object} data { symbol, targetTime, excludeWhaleTxHash }
 * @returns {Promise<ApiResponse<Object>>}
 */
export const replaySandbox = (data) => {
  return request({
    url: '/cognition/sandbox/replay',
    method: 'post',
    data
  })
}
