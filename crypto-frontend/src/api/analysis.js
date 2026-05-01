import request from '@/utils/request'

/**
 * 数据分析API
 * 对接后端 AnalysisController
 */

/**
 * 获取趋势分析
 * @param {string} symbol - 交易对，如 BTCUSDT
 * @param {number} period - 分析周期（分钟），默认60
 */
export const getTrendAnalysis = (symbol, period = 60) => {
  return request({
    url: `/analysis/trend/${symbol}`,
    method: 'get',
    params: { period }
  })
}

/**
 * 获取技术指标 (RSI, MACD, 布林带, KDJ)
 * @param {string} symbol - 交易对
 */
export const getTechnicalIndicators = (symbol) => {
  return request({
    url: `/analysis/indicators/${symbol}`,
    method: 'get'
  })
}

/**
 * 检测价格异常
 * @param {string} symbol - 交易对
 * @param {number} window - 检测窗口（分钟），默认30
 */
export const detectAnomalies = (symbol, window = 30) => {
  return request({
    url: `/analysis/anomaly/${symbol}`,
    method: 'get',
    params: { window }
  })
}

/**
 * 获取支撑位和压力位
 * @param {string} symbol - 交易对
 * @param {number} hours - 分析时间窗口（小时），默认24
 */
export const getSupportResistanceLevels = (symbol, hours = 24) => {
  return request({
    url: `/analysis/levels/${symbol}`,
    method: 'get',
    params: { hours }
  })
}

/**
 * 获取市场情绪分析
 * @param {string} symbol - 交易对
 */
export const getMarketSentiment = (symbol) => {
  return request({
    url: `/analysis/sentiment/${symbol}`,
    method: 'get'
  })
}

/**
 * 获取综合分析报告
 * @param {string} symbol - 交易对
 */
export const getComprehensiveReport = (symbol) => {
  return request({
    url: `/analysis/report/${symbol}`,
    method: 'get'
  })
}

/**
 * 批量获取市场概览分析
 * @param {string[]} symbols - 交易对数组
 */
export const batchGetMarketOverview = (symbols) => {
  return request({
    url: '/analysis/overview',
    method: 'get',
    params: { symbols: symbols.join(',') }
  })
}

/**
 * 获取波动率分析
 * @param {string} symbol - 交易对
 * @param {number} hours - 分析时间窗口（小时），默认24
 */
export const getVolatilityAnalysis = (symbol, hours = 24) => {
  return request({
    url: `/analysis/volatility/${symbol}`,
    method: 'get',
    params: { hours }
  })
}

/**
 * 获取相关性分析
 * @param {string[]} symbols - 交易对数组
 * @param {number} hours - 分析时间窗口（小时），默认24
 */
export const getCorrelationAnalysis = (symbols, hours = 24) => {
  return request({
    url: '/analysis/correlation',
    method: 'get',
    params: { 
      symbols: symbols.join(','),
      hours 
    }
  })
}

/**
 * v2: 获取回测归因分析
 * @param {string} runId - 回测运行ID
 */
export const getBacktestAttributionV2 = (runId) => {
  return request({
    url: `/v2/analysis/attribution/${runId}`,
    method: 'get'
  })
}

/**
 * v2: 获取模型信号
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} limit - 返回条数
 * @param {string} timeframe - 特征周期
 */
export const getModelSignals = (symbol, model = '', limit = 120, timeframe = '1m') => {
  return request({
    url: '/v2/analysis/model/signals',
    method: 'get',
    params: { symbol, model, limit, timeframe }
  })
}

/**
 * v2: 获取模型漂移
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} limit - 返回条数
 */
export const getModelDrift = (symbol, model = '', limit = 48) => {
  return request({
    url: '/v2/analysis/model/drift',
    method: 'get',
    params: { symbol, model, limit }
  })
}

/**
 * v2: 获取模型信号后验评估
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} horizonMinutes - 评估窗口（分钟，可选）
 * @param {number} limit - 返回条数
 */
export const getModelOutcomes = (symbol, model = '', horizonMinutes = undefined, limit = 120) => {
  return request({
    url: '/v2/analysis/model/outcomes',
    method: 'get',
    params: { symbol, model, horizonMinutes, limit }
  })
}

/**
 * v2: 获取模型后验聚合评分卡
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} recentHours - 最近统计窗口（小时）
 * @param {number} limit - 返回条数
 */
export const getModelOutcomeScorecard = (symbol, model = '', recentHours = 72, limit = 12) => {
  return request({
    url: '/v2/analysis/model/scorecard',
    method: 'get',
    params: { symbol, model, recentHours, limit }
  })
}

/**
 * v2: 获取模型治理快照（Champion/Challenger + 物理 Registry）
 * @param {string} symbol - 交易对
 * @param {number} recentHours - 最近统计窗口（小时）
 */
export const getModelGovernance = (symbol, recentHours = 72) => {
  return request({
    url: '/v2/analysis/model/governance',
    method: 'get',
    params: { symbol, recentHours }
  })
}

/**
 * v2: 审批模型产物，进入可晋升状态
 * @param {Object} payload - { role, modelName, modelVersion, operator, reason }
 */
export const approveModelArtifact = (payload = {}) => {
  return request({
    url: '/v2/analysis/model/registry/approve',
    method: 'post',
    data: payload
  })
}

/**
 * v2: 晋升模型产物为当前角色 ACTIVE 版本
 * @param {Object} payload - { role, modelName, modelVersion, operator, reason }
 */
export const promoteModelArtifact = (payload = {}) => {
  return request({
    url: '/v2/analysis/model/registry/promote',
    method: 'post',
    data: payload
  })
}

/**
 * v2: 回滚模型产物为当前角色 ACTIVE 版本
 * @param {Object} payload - { role, modelName, modelVersion, operator, reason }
 */
export const rollbackModelArtifact = (payload = {}) => {
  return request({
    url: '/v2/analysis/model/registry/rollback',
    method: 'post',
    data: payload
  })
}

/**
 * v2: 获取多时间框架共振分析
 * @param {string} symbol - 交易对
 */
export const getTimeframeConfluence = (symbol) => {
  return request({
    url: '/v2/analysis/timeframe/confluence',
    method: 'get',
    params: { symbol }
  })
}

/**
 * v2: 获取实时风控决策
 * @param {string} symbol - 交易对
 * @param {Object} params - { accountEquity, riskPct }
 */
export const getRiskDecision = (symbol, params = {}) => {
  return request({
    url: '/v2/analysis/risk/decision',
    method: 'get',
    params: { symbol, ...params }
  })
}

/**
 * v2: 获取链上交易所流向证据
 * @param {string} symbol - 交易对
 * @param {Object} params - { recentHours, limit }
 */
export const getOnChainExchangeFlow = (symbol, params = {}) => {
  return request({
    url: '/v2/analysis/onchain/exchange-flow',
    method: 'get',
    params: { symbol, ...params }
  })
}

/**
 * v2: 获取数据质量报告（跨交易对汇总）
 * @param {Object} params - 查询参数 { symbols, range }
 */
export const getQualityReport = (params = {}) => {
  return request({
    url: '/v2/analysis/quality-report',
    method: 'get',
    params
  })
}

/**
 * v2: 获取 DQ 隔离事件明细
 * @param {Object} params - 查询参数 { symbol, exchange, reasonCode, limit }
 */
export const getDqQuarantine = (params = {}) => {
  return request({
    url: '/v2/analysis/dq/quarantine',
    method: 'get',
    params
  })
}

/**
 * v2: 人工确认当前 DQ incident
 * @param {Object} payload - { operator, note, ticketId, holdMs }
 */
export const acknowledgeDqIncident = (payload = {}) => {
  return request({
    url: '/v2/monitor/dq/incident/ack',
    method: 'post',
    data: payload
  })
}

/**
 * v2: 应用人工 DQ remediation override
 * @param {Object} payload - { operator, note, ticketId, exchange, suppressedSymbols, forceLoadShedding, pauseExchange, holdMs }
 */
export const applyManualDqOverride = (payload = {}) => {
  return request({
    url: '/v2/monitor/dq/remediation/manual',
    method: 'post',
    data: payload
  })
}

/**
 * v2: 释放人工 DQ remediation override
 * @param {Object} payload - { operator, note, ticketId }
 */
export const releaseManualDqOverride = (payload = {}) => {
  return request({
    url: '/v2/monitor/dq/remediation/manual/release',
    method: 'post',
    data: payload
  })
}

/**
 * v2: 获取 DQ 自治闭环状态
 */
export const getDqAutonomyStatus = () => {
  return request({
    url: '/v2/monitor/dq/autonomy',
    method: 'get'
  })
}

/**
 * v2: 获取因子分析（特征重要性排名）
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 */
export const getFactorAnalysis = (symbol, model = '') => {
  return request({
    url: '/v2/analysis/factors',
    method: 'get',
    params: { symbol, model }
  })
}

/**
 * v2: 获取数据流管道状态
 */
export const getPipelineStatus = () => {
  return request({
    url: '/v2/monitor/pipeline',
    method: 'get'
  })
}

/**
 * v2: 获取最近回测运行历史
 * @param {number} limit - 返回条数
 */
export const getRecentBacktestRuns = (limit = 20) => {
  return request({
    url: '/v2/analysis/backtest/runs/recent',
    method: 'get',
    params: { limit }
  })
}
