import request from '@/utils/request'
import { devWarn } from '@/utils/devLog'

/*
 * [3.1.0] Java agent 已退役，对话推理与持久化由 Python 认知 Sidecar 独占。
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

// viewSpec：后端 orchestrator 从 ReAct 证据合成的动态视图规格({type,title,data})。
// DynamicViewRenderer 接受对象或字符串，直接透传即可（无证据时为 null，前端优雅跳过）。
const normalizeAgentResponse = (resp) => ({
  messageId: `agent-${Date.now()}`,
  sessionId: resp?.sessionId,
  sender: 'agent',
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
 * [卡 1.10] 上报告警 → 决策全生命周期事件埋点。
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
 * 发起多轮智能对话 (ReAct 推理大脑)。
 * 转发 Python Sidecar /agent/chat（有状态：Sidecar 自动持久化会话/消息/步骤）。
 *
 * @param {Object} data { sessionId, symbol, message }
 * @param {AbortSignal} [signal] 可选中止信号，支持用户取消长时 ReAct 推理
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
    url: `/cognition/chat/sessions/${sessionId}/messages`,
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
    url: `/cognition/chat/sessions/${sessionId}`,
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
 * 30天历史数据 Dry-Run 诊断接口：在 Mini-Cluster 回放 CEP 规则并返回评估诊断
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
