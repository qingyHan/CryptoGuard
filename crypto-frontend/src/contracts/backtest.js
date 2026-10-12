/** @typedef {'KLINE'|'TRADE'} BacktestDataSource */
/** @typedef {'BAR'|'TICK'} BacktestEngineMode */
/** 时间使用 Unix 毫秒；initialCash 省略时由服务端默认设为 10000。 */
/** @typedef {{strategyType?: string, symbol: string, startTime: number, endTime: number, interval?: string, dataSource?: BacktestDataSource, engineMode?: BacktestEngineMode, initialCash?: number, strategyParams?: Record<string, unknown>, feeRate?: number, slippageBps?: number, positionSize?: number}} BacktestRunParams */
/** @typedef {{runId?: string, data?: {runId?: string, [key: string]: unknown}, [key: string]: unknown}} BacktestCreateResponse */
/** @typedef {{runId: string, [key: string]: unknown}} BacktestCreatePayload */
/** @typedef {{runId?: string, status?: string, [key: string]: unknown}} BacktestRun */
/** @typedef {BacktestRun[]} RecentBacktestRunsResponse */

/** @param {unknown} response @param {string} message @returns {unknown} */
function unwrapResponse(response, message) {
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error(message), { status: response.code })
    }
    return 'data' in response ? response.data : response
  }
  return response
}

/** @param {unknown} response @returns {unknown[]} */
export function parseStrategyCatalog(response) {
  const data = unwrapResponse(response, '策略目录请求未成功')
  /** @param {unknown} item */
  const invalidItem = (item) => {
    if (typeof item === 'string') return item.trim().length === 0
    if (!item || typeof item !== 'object' || Array.isArray(item)) return true
    const record = /** @type {Record<string, unknown>} */ (item)
    return !['id', 'code', 'name'].some((key) => {
      const value = record[key]
      return typeof value === 'string' ? value.trim().length > 0 : Number.isFinite(value)
    })
  }
  if (!Array.isArray(data) || data.some(invalidItem)) {
    throw new Error('策略目录响应格式无效')
  }
  return data
}

/** @param {unknown} response @returns {RecentBacktestRunsResponse} */
export function parseRecentBacktestRuns(response) {
  const data = unwrapResponse(response, '回测历史请求未成功')
  if (
    !Array.isArray(data) ||
    data.some((run) => !run || typeof run !== 'object' || Array.isArray(run))
  ) {
    throw new Error('回测历史响应格式无效')
  }
  return data
}

/** @param {unknown} response @returns {BacktestCreatePayload} */
export function parseBacktestCreateResponse(response) {
  const data = unwrapResponse(response, '回测创建请求未成功')
  const payload = /** @type {Record<string, unknown>} */ (data)
  if (
    !data ||
    typeof data !== 'object' ||
    typeof payload.runId !== 'string' ||
    !/^[a-f0-9]{32}$/.test(payload.runId)
  ) {
    throw new Error('回测创建响应格式无效')
  }
  return /** @type {BacktestCreatePayload} */ (payload)
}

/** @param {unknown} response @returns {BacktestRun} */
export function parseBacktestRunResponse(response) {
  const data = unwrapResponse(response, '回测详情请求未成功')
  if (!data || typeof data !== 'object' || Array.isArray(data))
    throw new Error('回测详情响应格式无效')
  return /** @type {BacktestRun} */ (data)
}

/** @param {unknown} response @param {string} message @returns {unknown[]} */
export function parseBacktestArrayResponse(response, message) {
  const data = unwrapResponse(response, '回测明细请求未成功')
  if (
    !Array.isArray(data) ||
    data.some((item) => !item || typeof item !== 'object' || Array.isArray(item))
  ) {
    throw new Error(message)
  }
  return data
}

export {}
