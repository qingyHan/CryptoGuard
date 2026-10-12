import request from '@/utils/request'

/** @param {unknown} res */
const unwrapData = (res) => {
  if (res && typeof res === 'object' && 'code' in res && res.code !== 200) {
    throw Object.assign(new Error('用户偏好请求未成功'), { status: res.code })
  }
  return res && typeof res === 'object' && 'data' in res ? res.data : res
}
/** @type {(res: unknown) => import('@/contracts/userPreference').UserSymbolPreferences} */
const unwrapPreferences = (res) => {
  const data = unwrapData(res)
  const preference =
    data && typeof data === 'object' ? /** @type {{selectedSymbols?: unknown}} */ (data) : null
  if (
    !preference ||
    !Array.isArray(preference.selectedSymbols) ||
    preference.selectedSymbols.some((symbol) => typeof symbol !== 'string' || !symbol.trim())
  ) {
    throw new Error('用户交易对偏好响应格式无效')
  }
  return /** @type {import('@/contracts/userPreference').UserSymbolPreferences} */ (data)
}
/** @type {(res: unknown) => import('@/contracts/userPreference').SupportedQuoteCurrency[]} */
const unwrapQuoteCurrencies = (res) => {
  const data = unwrapData(res)
  if (
    !Array.isArray(data) ||
    data.some(
      (item) =>
        !item ||
        typeof item !== 'object' ||
        Array.isArray(item) ||
        typeof item.quoteCurrency !== 'string' ||
        !item.quoteCurrency.trim()
    )
  )
    throw new Error('计价货币响应格式无效')
  return /** @type {import('@/contracts/userPreference').SupportedQuoteCurrency[]} */ (data)
}

/** @param {unknown} symbols */
const assertSymbols = (symbols) => {
  if (
    !Array.isArray(symbols) ||
    symbols.some((symbol) => typeof symbol !== 'string' || !symbol.trim())
  ) {
    throw new Error('用户交易对偏好请求格式无效')
  }
}

/**
 * 获取用户交易对偏好
 */
/** @returns {Promise<import('@/contracts/userPreference').UserSymbolPreferences>} */
export const getUserSymbolPreferences = () => {
  return request({
    url: '/user/symbols',
    method: 'get'
  }).then(unwrapPreferences)
}

/**
 * 更新用户交易对偏好
 * @param {string[]} symbols
 */
/** @returns {Promise<import('@/contracts/userPreference').UserSymbolPreferences>} */
export const updateUserSymbolPreferences = (/** @type {string[]} */ symbols) => {
  assertSymbols(symbols)
  return request({
    url: '/user/symbols',
    method: 'put',
    data: { symbols }
  }).then(unwrapPreferences)
}

/**
 * 用户自定义添加交易对（自动校验）
 */
/** @param {string} symbol @param {string} quoteCurrency */
/** @returns {Promise<import('@/contracts/userPreference').UserSymbolPreferences>} */
export const addCustomUserSymbolPreference = (
  /** @type {string} */ symbol,
  /** @type {string} */ quoteCurrency
) => {
  if (
    typeof symbol !== 'string' ||
    !symbol.trim() ||
    typeof quoteCurrency !== 'string' ||
    !quoteCurrency.trim()
  ) {
    throw new Error('自定义交易对请求格式无效')
  }
  return request({
    url: '/user/preferences/symbols/custom',
    method: 'post',
    data: { symbol, quoteCurrency }
  }).then(unwrapPreferences)
}

/**
 * 获取用户可用计价货币列表
 */
/** @returns {Promise<import('@/contracts/userPreference').SupportedQuoteCurrency[]>} */
export const getUserSupportedQuoteCurrencies = () => {
  return request({
    url: '/user/preferences/symbols/quote-currencies',
    method: 'get'
  }).then(unwrapQuoteCurrencies)
}
