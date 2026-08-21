import request from '@/utils/request'

/**
 * 策略回测API
 * 对接后端 BacktestController
 */

/**
 * 执行MACD策略回测
 * @param {Object} params - 回测参数
 * @param {string} params.symbol - 交易对
 * @param {string} params.startTime - 开始时间 (ISO格式)
 * @param {string} params.endTime - 结束时间 (ISO格式)
 * @param {string} params.interval - K线周期，如 '1m', '5m', '1h'
 * @param {string} params.dataSource - 数据源: KLINE | TRADE
 * @param {string} params.engineMode - 引擎模式: BAR | TICK
 * @param {number} params.initialCapital - 初始资金
 * @param {number} params.fastPeriod - MACD快线周期，默认12
 * @param {number} params.slowPeriod - MACD慢线周期，默认26
 * @param {number} params.signalPeriod - MACD信号线周期，默认9
 */
export const runMACDBacktest = (params) => {
  return runBacktestWithPreset(params, 'MACD')
}

/**
 * 执行RSI策略回测
 * @param {Object} params - 回测参数
 * @param {string} params.symbol - 交易对
 * @param {string} params.startTime - 开始时间 (ISO格式)
 * @param {string} params.endTime - 结束时间 (ISO格式)
 * @param {string} params.interval - K线周期
 * @param {string} params.dataSource - 数据源: KLINE | TRADE
 * @param {string} params.engineMode - 引擎模式: BAR | TICK
 * @param {number} params.initialCapital - 初始资金
 * @param {number} params.rsiPeriod - RSI周期，默认14
 * @param {number} params.oversoldThreshold - 超卖阈值，默认30
 * @param {number} params.overboughtThreshold - 超买阈值，默认70
 */
export const runRSIBacktest = (params) => {
  return runBacktestWithPreset(params, 'RSI')
}

/**
 * 获取可用回测策略列表
 */
export const getAvailableStrategies = () => {
  return request({
    url: '/backtests/strategies',
    method: 'get'
  })
}

/**
 * 创建回测运行
 */
export const createBacktestRun = (params) => {
  return request({
    url: '/backtests/runs',
    method: 'post',
    data: params
  })
}

/**
 * 获取回测运行详情
 */
export const getBacktestRun = (runId) => {
  return request({
    url: `/backtests/runs/${runId}`,
    method: 'get'
  })
}

/**
 * 获取回测运行交易明细
 */
export const getBacktestRunTrades = (runId) => {
  return request({
    url: `/backtests/runs/${runId}/trades`,
    method: 'get'
  })
}

/**
 * 获取回测运行权益曲线
 */
export const getBacktestRunEquity = (runId) => {
  return request({
    url: `/backtests/runs/${runId}/equity`,
    method: 'get'
  })
}

/**
 * 从可访问的持久化回测创建实时模拟盘账户。
 * 请求不携带回测参数或结果，服务端以 runId 重新读取可信快照。
 */
export const createPaperTradingAccountFromBacktest = (runId) => {
  return request({
    url: `/backtests/runs/${runId}/paper-trading-account`,
    method: 'post'
  })
}

/**
 * 便捷执行回测（创建运行 + 拉取结果）
 */
export const runBacktest = async (params) => {
  const run = await createBacktestRun(params)
  const runId = run?.runId || run?.data?.runId
  if (!runId) {
    return run
  }
  return getBacktestRun(runId)
}

const runBacktestWithPreset = async (params, strategyType) => {
  return runBacktest({ ...params, strategyType })
}
