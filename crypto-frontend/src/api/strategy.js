import request from '@/utils/request'
import {
  parseStrategiesResponse,
  parseStrategyObjectResponse,
  parseStrategyActionResponse
} from '@/contracts/strategy'

/**
 * 获取策略列表
 */
/**
 * @param {Record<string, unknown>|undefined} params
 * @returns {Promise<import('@/contracts/strategy').StrategyListResponse|import('@/contracts/strategy').StrategyRecord[]>}
 */
export const getStrategies = (params) => {
  return request({
    url: '/strategies',
    method: 'get',
    params
  }).then(parseStrategiesResponse)
}

/**
 * 获取策略详情
 */
/** @param {string|number} strategyId @returns {Promise<import('@/contracts/strategy').StrategyDetailResponse>} */
export const getStrategyDetail = (strategyId) => {
  return request({
    url: `/strategies/${strategyId}`,
    method: 'get'
  }).then(parseStrategyObjectResponse)
}

/**
 * 创建策略
 */
/** @param {import('@/contracts/strategy').StrategyWrite} data @returns {Promise<import('@/contracts/strategy').StrategyMutationResponse>} */
export const createStrategy = (data) => {
  return request({
    url: '/strategies',
    method: 'post',
    data
  }).then(parseStrategyObjectResponse)
}

/**
 * 更新策略
 */
/** @param {string|number} strategyId @param {import('@/contracts/strategy').StrategyWrite} data @returns {Promise<import('@/contracts/strategy').StrategyMutationResponse>} */
export const updateStrategy = (strategyId, data) => {
  return request({
    url: `/strategies/${strategyId}`,
    method: 'put',
    data
  }).then(parseStrategyObjectResponse)
}

/**
 * 删除策略
 */
/** @param {string|number} strategyId @returns {Promise<import('@/contracts/strategy').StrategyActionResponse>} */
export const deleteStrategy = (strategyId) => {
  return request({
    url: `/strategies/${strategyId}`,
    method: 'delete'
  }).then(parseStrategyActionResponse)
}

/**
 * 启用/禁用策略
 * 注意：后端期望 enabled 作为 URL 查询参数
 */
/** @param {string|number} strategyId @param {boolean} enabled @returns {Promise<import('@/contracts/strategy').StrategyActionResponse>} */
export const toggleStrategy = (strategyId, enabled) => {
  return request({
    url: `/strategies/${strategyId}/toggle`,
    method: 'put',
    params: { enabled } // 使用 params 而非 data，作为 URL 查询参数
  }).then(parseStrategyActionResponse)
}

/**
 * 校验策略参数是否合法
 * @param {Object} data - 策略配置
 */
export const validateStrategy = (data) => {
  return request({
    url: '/strategies/validate',
    method: 'post',
    data
  }).then(parseStrategyActionResponse)
}

/**
 * 获取策略运行统计（触发次数、胜率等）
 * @returns {Promise<import('@/contracts/strategy').StrategyStatisticsResponse>}
 */
export const getStrategyStatistics = () => {
  return request({
    url: '/strategies/statistics',
    method: 'get'
  }).then(parseStrategyObjectResponse)
}
