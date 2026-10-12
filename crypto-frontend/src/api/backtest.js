import transport from '@/utils/request'
import {
  parseBacktestArrayResponse,
  parseBacktestCreateResponse,
  parseBacktestRunResponse,
  parseStrategyCatalog
} from '@/contracts/backtest'

const request =
  /** @type {<T>(config: import('axios').AxiosRequestConfig) => Promise<import('@/contracts/http').ApiResponse<T>>} */ (
    /** @type {unknown} */ (transport)
  )

/** @param {string|number} runId */
const validRunId = (runId) => /^[a-f0-9]{32}$/.test(String(runId || ''))

/**
 * 策略回测API
 * 对接后端 BacktestRunController；参数遵循 BacktestParams DTO。
 */

/**
 * 执行MACD策略回测
 * 快慢线等策略参数通过 strategyParams 传递。
 */
/** @param {import('@/contracts/backtest').BacktestRunParams} params */
export const runMACDBacktest = (params) => {
  return runBacktestWithPreset(params, 'MACD')
}

/**
 * 执行RSI策略回测
 * 周期及阈值等策略参数通过 strategyParams 传递。
 */
/** @param {import('@/contracts/backtest').BacktestRunParams} params */
export const runRSIBacktest = (params) => {
  return runBacktestWithPreset(params, 'RSI')
}

/**
 * 获取可用回测策略列表
 */
/** @returns {Promise<unknown[]>} */
export const getAvailableStrategies = () => {
  return request({
    url: '/backtests/strategies',
    method: 'get'
  }).then(parseStrategyCatalog)
}

/**
 * 创建回测运行
 */
/** @param {import('@/contracts/backtest').BacktestRunParams} params @returns {Promise<import('@/contracts/backtest').BacktestCreatePayload>} */
export const createBacktestRun = (params) => {
  return request({
    url: '/backtests/runs',
    method: 'post',
    data: params
  }).then(parseBacktestCreateResponse)
}

/**
 * 获取回测运行详情
 */
/** @param {string|number} runId @returns {Promise<import('@/contracts/backtest').BacktestRun>} */
export const getBacktestRun = (runId) => {
  if (!validRunId(runId)) return Promise.reject(new Error('回测运行 ID 格式无效'))
  return request({
    url: `/backtests/runs/${runId}`,
    method: 'get'
  }).then(parseBacktestRunResponse)
}

/**
 * 获取回测运行交易明细
 */
/** @param {string|number} runId @returns {Promise<unknown[]>} */
export const getBacktestRunTrades = (runId) => {
  if (!validRunId(runId)) return Promise.reject(new Error('回测运行 ID 格式无效'))
  return request({
    url: `/backtests/runs/${runId}/trades`,
    method: 'get'
  }).then((response) => parseBacktestArrayResponse(response, '回测交易明细响应格式无效'))
}

/**
 * 获取回测运行权益曲线
 */
/** @param {string|number} runId @returns {Promise<unknown[]>} */
export const getBacktestRunEquity = (runId) => {
  if (!validRunId(runId)) return Promise.reject(new Error('回测运行 ID 格式无效'))
  return request({
    url: `/backtests/runs/${runId}/equity`,
    method: 'get'
  }).then((response) => parseBacktestArrayResponse(response, '回测权益曲线响应格式无效'))
}

/**
 * 从可访问的持久化回测创建实时模拟盘账户。
 * 请求不携带回测参数或结果，服务端以 runId 重新读取可信快照。
 */
/** @param {string|number} runId @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/paperTrading').PaperTradingSnapshot>>} */
export const createPaperTradingAccountFromBacktest = (runId) => {
  if (!validRunId(runId)) return Promise.reject(new Error('回测运行 ID 格式无效'))
  return request({
    url: `/backtests/runs/${runId}/paper-trading-account`,
    method: 'post'
  })
}

/**
 * 便捷执行回测（创建运行 + 拉取结果）
 */
/** @param {import('@/contracts/backtest').BacktestRunParams} params */
export const runBacktest = async (params) => {
  const run = await createBacktestRun(params)
  return getBacktestRun(run.runId)
}

/** @param {import('@/contracts/backtest').BacktestRunParams} params @param {string} strategyType */
const runBacktestWithPreset = async (params, strategyType) => {
  return runBacktest({ ...params, strategyType })
}
