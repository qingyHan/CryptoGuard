import request from '@/utils/request'

const unwrapData = (res) => res?.data ?? res

/**
 * 获取用户交易对偏好
 */
export const getUserSymbolPreferences = () => {
  return request({
    url: '/v2/user/symbols',
    method: 'get'
  }).then(unwrapData)
}

/**
 * 更新用户交易对偏好
 * @param {string[]} symbols
 */
export const updateUserSymbolPreferences = (symbols) => {
  return request({
    url: '/v2/user/symbols',
    method: 'put',
    data: { symbols }
  }).then(unwrapData)
}

/**
 * 用户自定义添加交易对（自动校验）
 */
export const addCustomUserSymbolPreference = (symbol, quoteCurrency) => {
  return request({
    url: '/v2/user/preferences/symbols/custom',
    method: 'post',
    data: { symbol, quoteCurrency }
  }).then(unwrapData)
}

/**
 * 获取用户可用计价货币列表
 */
export const getUserSupportedQuoteCurrencies = () => {
  return request({
    url: '/v2/user/preferences/symbols/quote-currencies',
    method: 'get'
  }).then(unwrapData)
}
