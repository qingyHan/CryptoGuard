/** @typedef {{symbol?: string, exchange?: string, recentHours?: number, minSpreadPct?: number, limit?: number}} ArbitrageQuery */
/** @typedef {{summary?: Record<string, unknown>, topSymbols?: unknown[], topRoutes?: unknown[], sourceBreakdown?: Record<string, unknown>, items?: Record<string, unknown>[], [key: string]: unknown}} ArbitrageResponse */

/** @param {unknown} response @returns {ArbitrageResponse} */
export function parseArbitrageResponse(response) {
  let data = response
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error('套利请求未成功'), { status: response.code })
    }
    data = 'data' in response ? response.data : response
  }
  const record =
    data && typeof data === 'object' && !Array.isArray(data)
      ? /** @type {Record<string, unknown>} */ (data)
      : null
  if (
    !record ||
    !Array.isArray(record.items) ||
    !Array.isArray(record.topSymbols) ||
    !Array.isArray(record.topRoutes)
  ) {
    throw new Error('套利响应格式无效')
  }
  return record
}
export {}
