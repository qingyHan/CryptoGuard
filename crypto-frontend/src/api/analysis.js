import request from '@/utils/request'
import { parseRecentBacktestRuns } from '@/contracts/backtest'
import { parseModelAnalysisEnvelope, parseDqResponse } from '@/contracts/analysis'

/**
 * 数据分析API
 * 对接后端 AnalysisController
 */

/**
 * 获取趋势分析
 * @param {string} symbol - 交易对，如 BTCUSDT
 * @param {number} period - 分析周期（分钟），默认60
 */
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string} symbol @param {number} period */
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
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string} symbol */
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
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string} symbol @param {number} window */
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
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string} symbol @param {number} hours */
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
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string} symbol */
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
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string} symbol @param {number} hours */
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
/** @returns {Promise<import('@/contracts/analysis').AnalysisResponse>} */
/** @param {string[]} symbols @param {number} hours */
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
 * 获取回测归因分析
 * @param {string} runId - 回测运行ID
 */
export const getBacktestAttribution = (runId) => {
  return request({
    url: `/analysis/attribution/${runId}`,
    method: 'get'
  })
}

/**
 * 获取模型信号
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} limit - 返回条数
 * @param {string} timeframe - 特征周期
 */
export const getModelSignals = (symbol, model = '', limit = 120, timeframe = '1m') => {
  return request({
    url: '/analysis/model/signals',
    method: 'get',
    params: { symbol, model, limit, timeframe }
  }).then(parseModelAnalysisEnvelope)
}

/**
 * 获取模型漂移
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} limit - 返回条数
 */
export const getModelDrift = (symbol, model = '', limit = 48) => {
  return request({
    url: '/analysis/model/drift',
    method: 'get',
    params: { symbol, model, limit }
  }).then(parseModelAnalysisEnvelope)
}

/**
 * 获取模型信号后验评估
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} horizonMinutes - 评估窗口（分钟，可选）
 * @param {number} limit - 返回条数
 */
export const getModelOutcomes = (
  symbol,
  model = '',
  /** @type {number|undefined} */ horizonMinutes = undefined,
  limit = 120
) => {
  return request({
    url: '/analysis/model/outcomes',
    method: 'get',
    params: { symbol, model, horizonMinutes, limit }
  }).then(parseModelAnalysisEnvelope)
}

/**
 * 获取模型后验聚合评分卡
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 * @param {number} recentHours - 最近统计窗口（小时）
 * @param {number} limit - 返回条数
 */
export const getModelOutcomeScorecard = (symbol, model = '', recentHours = 72, limit = 12) => {
  return request({
    url: '/analysis/model/scorecard',
    method: 'get',
    params: { symbol, model, recentHours, limit }
  })
}

/**
 * 获取模型治理快照（Champion/Challenger + 物理 Registry）
 * @param {string} symbol - 交易对
 * @param {number} recentHours - 最近统计窗口（小时）
 */
export const getModelGovernance = (symbol, recentHours = 72) => {
  return request({
    url: '/analysis/model/governance',
    method: 'get',
    params: { symbol, recentHours }
  })
}

/**
 * 审批模型产物，进入可晋升状态
 * @param {Object} payload - { role, modelName, modelVersion, reason }；操作人由服务端认证上下文确定
 */
export const approveModelArtifact = (payload = {}) => {
  return request({
    url: '/analysis/model/registry/approve',
    method: 'post',
    data: payload
  })
}

/**
 * 晋升模型产物为当前角色 ACTIVE 版本
 * @param {Object} payload - { role, modelName, modelVersion, reason }；仅允许晋升已审批版本
 */
export const promoteModelArtifact = (payload = {}) => {
  return request({
    url: '/analysis/model/registry/promote',
    method: 'post',
    data: payload
  })
}

/**
 * 回滚模型产物为当前角色 ACTIVE 版本
 * @param {Object} payload - { role, modelName, modelVersion, reason }；仅允许恢复已退役版本
 */
export const rollbackModelArtifact = (payload = {}) => {
  return request({
    url: '/analysis/model/registry/rollback',
    method: 'post',
    data: payload
  })
}

/**
 * 获取多时间框架共振分析
 * @param {string} symbol - 交易对
 */
export const getTimeframeConfluence = (symbol) => {
  return request({
    url: '/analysis/timeframe/confluence',
    method: 'get',
    params: { symbol }
  })
}

/**
 * 获取实时风控决策
 * @param {string} symbol - 交易对
 * @param {Object} params - { accountEquity, riskPct }
 */
export const getRiskDecision = (symbol, params = {}) => {
  return request({
    url: '/analysis/risk/decision',
    method: 'get',
    params: { symbol, ...params }
  })
}

/**
 * 获取链上交易所流向证据
 * @param {string} symbol - 交易对
 * @param {Object} params - { recentHours, limit }
 */
export const getOnChainExchangeFlow = (symbol, params = {}) => {
  return request({
    url: '/analysis/onchain/exchange-flow',
    method: 'get',
    params: { symbol, ...params }
  })
}

/**
 * 获取数据质量报告（跨交易对汇总）
 * @param {Object} params - 查询参数 { symbols, range }
 */
export const getQualityReport = (params = {}) => {
  return request({
    url: '/analysis/quality-report',
    method: 'get',
    params
  })
}

/**
 * 获取 DQ 隔离事件明细
 * @param {Object} params - 查询参数 { symbol, exchange, reasonCode, limit }
 */
export const getDqQuarantine = (params = {}) => {
  return request({
    url: '/analysis/dq/quarantine',
    method: 'get',
    params
  }).then(parseDqResponse)
}

/**
 * 人工确认当前 DQ incident
 * @param {Object} payload - { operator, note, ticketId, holdMs }
 */
export const acknowledgeDqIncident = (payload = {}) => {
  return request({
    url: '/monitor/dq/incident/ack',
    method: 'post',
    data: payload
  }).then(parseDqResponse)
}

/**
 * 应用人工 DQ remediation override
 * @param {Object} payload - { operator, note, ticketId, exchange, suppressedSymbols, forceLoadShedding, pauseExchange, holdMs }
 */
export const applyManualDqOverride = (payload = {}) => {
  return request({
    url: '/monitor/dq/remediation/manual',
    method: 'post',
    data: payload
  }).then(parseDqResponse)
}

/**
 * 释放人工 DQ remediation override
 * @param {Object} payload - { operator, note, ticketId }
 */
export const releaseManualDqOverride = (payload = {}) => {
  return request({
    url: '/monitor/dq/remediation/manual/release',
    method: 'post',
    data: payload
  }).then(parseDqResponse)
}

/**
 * 获取 DQ 自治闭环状态
 */
export const getDqAutonomyStatus = () => {
  return request({
    url: '/monitor/dq/autonomy',
    method: 'get'
  }).then(parseDqResponse)
}

/**
 * 获取因子分析（特征重要性排名）
 * @param {string} symbol - 交易对
 * @param {string} model - 模型名称（可选）
 */
export const getFactorAnalysis = (symbol, model = '') => {
  return request({
    url: '/analysis/factors',
    method: 'get',
    params: { symbol, model }
  })
}

/**
 * 获取数据流管道状态
 */
export const getPipelineStatus = () => {
  return request({
    url: '/monitor/pipeline',
    method: 'get'
  })
}

/**
 * 获取最近回测运行历史
 * @param {number} limit - 返回条数
 */
/** @returns {Promise<import('@/contracts/backtest').RecentBacktestRunsResponse>} */
export const getRecentBacktestRuns = (limit = 20) => {
  return request({
    url: '/analysis/backtest/runs/recent',
    method: 'get',
    params: { limit }
  }).then(parseRecentBacktestRuns)
}
