/**
 * Decode the alert count without turning missing/forbidden data into zero.
 * Numeric strings are retained for legacy callers, but booleans and containers
 * must never reach Pinia as counts.
 * @param {unknown} response
 * @returns {number}
 */
export function parseUnreadCount(response) {
  let value = response
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error('未读预警数量请求未成功'), { status: response.code })
    }
    value = 'data' in response ? response.data : 'count' in response ? response.count : undefined
  }
  if (typeof value === 'string' && /^\d+$/.test(value.trim())) value = Number(value)
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) {
    throw new Error('未读预警数量响应格式无效')
  }
  return value
}
