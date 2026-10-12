/** @typedef {{symbol: string, strategyType: string, interval: string, initialCash: number, feeRate: number, slippageBps: number, positionSize: number}} PaperTradingAccountParams */
/** @typedef {{accountId?: string, symbol?: string, strategyType?: string, interval?: string, initialCash?: number, advisoryOnly?: boolean, sourceBacktestRunId?: string, sourceDataVersion?: string, lastBarTimestamp?: string|number, dataFreshnessMs?: number, signalSource?: string, dataSource?: string, result?: Record<string, unknown>, [key: string]: unknown}} PaperTradingSnapshot */
/** @typedef {{open: number, close: number, signal: string, [key: string]: unknown}} PaperTradingBar */
/** @typedef {{accountId?: string, [key: string]: unknown}} PaperTradingAccountResponse */
/** @typedef {{[key: string]: unknown}} PaperTradingPerformanceResponse */
/** @typedef {{[key: string]: unknown}} PaperTradingTradesResponse */

/** @param {unknown} response @returns {PaperTradingAccountResponse} */
export function parsePaperTradingAccountResponse(response) {
  let data = response
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error('模拟盘账户请求未成功'), { status: response.code })
    }
    data = 'data' in response ? response.data : response
  }
  if (
    !data ||
    typeof data !== 'object' ||
    Array.isArray(data) ||
    typeof (/** @type {Record<string, unknown>} */ (data).accountId) !== 'string' ||
    /** @type {string} */ (/** @type {Record<string, unknown>} */ (data).accountId).trim()
      .length === 0
  ) {
    throw new Error('模拟盘账户响应格式无效')
  }
  return /** @type {PaperTradingAccountResponse} */ (data)
}

export {}
