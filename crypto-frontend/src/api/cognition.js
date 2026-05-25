import request from '@/utils/request'

/**
 * 获取预警智能追因与叙事分析数据 (Why-Engine)
 * 
 * @param {string|number} alertId 预警的 ID (支持 Long ID 或 UUID)
 * @returns {Promise<ApiResponse<WhyResponse>>}
 */
export const getWhyAnalysis = (alertId) => {
  return request({
    url: `/api/v2/cognition/why/${alertId}`,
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
    url: '/api/v2/cognition/feedback',
    method: 'post',
    data: feedback
  })
}

/**
 * 获取认知分析平台的 KPI 决策统计数据
 *
 * @returns {Promise<ApiResponse<Object>>}
 */
export const getKpiReport = () => {
  return request({
    url: '/api/v2/cognition/kpi',
    method: 'get'
  })
}

/**
 * [卡 1.10] 上报告警 → 决策全生命周期事件埋点。
 *
 * 标准事件：
 *  - alert_view       : 用户查看了告警/WhyDrawer 打开
 *  - alert_action     : 用户对告警采取行动（采纳/否决/存疑）
 *  - evidence_drilldown : 用户从证据卡片下钻到原始数据
 *
 * @param {Object} payload {eventType, alertId, symbol?, latencyMs?, extra?}
 * @returns {Promise<ApiResponse<void>>}
 */
export const trackKpiEvent = (payload) => {
  // KPI 埋点是辅助路径，失败时不打扰用户主流程
  return request({
    url: '/api/v2/cognition/kpi/event',
    method: 'post',
    data: {
      eventType: payload.eventType,
      alertId: payload.alertId,
      symbol: payload.symbol || null,
      latencyMs: payload.latencyMs || null,
      clientTs: Date.now(),
      extra: payload.extra || null
    }
  }).catch((err) => {
    // 静默失败，仅 dev 提示
    if (import.meta.env.DEV) {
      // eslint-disable-next-line no-console
      console.warn('[cognition/kpi/event] track failed:', err && err.message)
    }
  })
}

/**
 * 发起多轮智能对话 (ReAct 推理大脑)
 * 
 * @param {Object} data { sessionId, symbol, message }
 * @returns {Promise<ApiResponse<ChatMessage>>}
 */
export const sendChatMessage = (data) => {
  return request({
    url: '/api/v2/cognition/chat',
    method: 'post',
    data
  })
}

/**
 * 获取用户多轮历史会话列表
 * 
 * @returns {Promise<ApiResponse<ChatSession[]>>}
 */
export const listChatSessions = () => {
  return request({
    url: '/api/v2/cognition/chat/sessions',
    method: 'get'
  })
}

/**
 * 获取指定会话的历史对话详情
 * 
 * @param {string} sessionId 会话 ID
 * @returns {Promise<ApiResponse<ChatMessage[]>>}
 */
export const getChatSessionMessages = (sessionId) => {
  return request({
    url: `/api/v2/cognition/chat/sessions/${sessionId}/messages`,
    method: 'get'
  })
}

/**
 * 删除指定会话及其关联的所有消息与步骤
 * 
 * @param {string} sessionId 会话 ID
 * @returns {Promise<ApiResponse<boolean>>}
 */
export const deleteChatSession = (sessionId) => {
  return request({
    url: `/api/v2/cognition/chat/sessions/${sessionId}`,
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
    url: '/api/v2/cognition/cep/compile',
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
    url: '/api/v2/cognition/cep/dryrun',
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
    url: '/api/v2/cognition/sandbox/replay',
    method: 'post',
    data
  })
}
