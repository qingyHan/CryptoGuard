import transport from '@/utils/request'
import {
  parseSymbolArray,
  parseSymbolConfigPage,
  parseSymbolObject
} from '@/contracts/symbolConfig'

/**
 * @template T
 * @param {Record<string, unknown>} config
 * @returns {Promise<T>}
 */
const request = (config) =>
  transport(config).then((response) => {
    // Validate before unwrapping; mutation callers retain the success envelope.
    if (response && typeof response === 'object' && 'code' in response && response.code !== 200) {
      throw Object.assign(new Error('交易对管理请求未成功'), { status: response.code })
    }
    // Axios types describe the transport response; our interceptor returns its body.
    return /** @type {T} */ (/** @type {unknown} */ (response))
  })

/** @param {Record<string, unknown>} config */
const requestData = (config) => request(config).then((response) => response?.data ?? response)

/**
 * 交易对配置管理API
 */

/**
 * 获取所有启用的交易对
 */
/** @returns {Promise<import('@/contracts/symbolConfig').SymbolConfig[]>} */
export const getActiveSymbols = () => {
  return requestData({
    url: '/symbol-config/active',
    method: 'get'
  }).then(
    (response) =>
      /** @type {import('@/contracts/symbolConfig').SymbolConfig[]} */ (
        parseSymbolArray(response, '启用交易对响应格式无效')
      )
  )
}

/**
 * 分页查询交易对配置
 */
/** @param {import('@/contracts/symbolConfig').SymbolConfigQuery} params @returns {Promise<import('@/contracts/symbolConfig').SymbolConfigPage>} */
export const querySymbolConfigs = (params) => {
  return requestData({
    url: '/symbol-config/page',
    method: 'get',
    params
  }).then(parseSymbolConfigPage)
}

/**
 * 根据ID获取交易对配置
 */
/** @param {string|number} id @returns {Promise<import('@/contracts/symbolConfig').SymbolConfig>} */
export const getSymbolConfigById = (id) => {
  return requestData({
    url: `/symbol-config/${id}`,
    method: 'get'
  })
}

/**
 * 新增交易对配置
 */
/** @param {import('@/contracts/symbolConfig').SymbolConfigWrite} data @returns {Promise<import('@/contracts/http').ApiResponse<string>>} */
export const addSymbolConfig = (data) => {
  return request({
    url: '/symbol-config',
    method: 'post',
    data
  })
}

/**
 * 更新交易对配置
 */
/** @param {string|number} id @param {import('@/contracts/symbolConfig').SymbolConfigWrite} data @returns {Promise<import('@/contracts/http').ApiResponse<string>>} */
export const updateSymbolConfig = (id, data) => {
  return request({
    url: `/symbol-config/${id}`,
    method: 'put',
    data
  })
}

/**
 * 删除交易对配置
 */
/** @param {string|number} id @returns {Promise<import('@/contracts/http').ApiResponse<string>>} */
export const deleteSymbolConfig = (id) => {
  return request({
    url: `/symbol-config/${id}`,
    method: 'delete'
  })
}

/**
 * 启用/禁用交易对
 */
/** @param {string|number} id @param {boolean} isActive @returns {Promise<import('@/contracts/http').ApiResponse<string>>} */
export const toggleSymbolStatus = (id, isActive) => {
  return request({
    url: `/symbol-config/${id}/toggle`,
    method: 'patch',
    params: { isActive }
  })
}

/**
 * 批量删除交易对
 */
/** @param {(string|number)[]} ids @returns {Promise<import('@/contracts/http').ApiResponse<string>>} */
export const batchDeleteSymbols = (ids) => {
  return request({
    url: '/symbol-config/batch',
    method: 'delete',
    data: ids
  })
}

/**
 * 获取所有可采集的交易对
 */
/** @returns {Promise<import('@/contracts/symbolConfig').SymbolConfig[]>} */
export const getCollectableSymbols = () => {
  return requestData({
    url: '/symbol-config/collectable',
    method: 'get'
  }).then(
    (response) =>
      /** @type {import('@/contracts/symbolConfig').SymbolConfig[]} */ (
        parseSymbolArray(response, '可采集交易对响应格式无效')
      )
  )
}

/**
 * 获取候选交易对（来自交易所映射中心）
 */
/** @returns {Promise<import('@/contracts/symbolConfig').SymbolCandidate[]>} */
export const getSymbolCandidates = (params = {}) => {
  if (typeof params === 'boolean') {
    params = { onlyMissing: params }
  }
  const finalParams = {
    onlyMissing: true,
    minExchangeCount: 1,
    enabledOnly: true,
    ...params
  }
  return requestData({
    url: '/symbol-config/candidates',
    method: 'get',
    params: finalParams
  })
}

/**
 * 获取候选池可用计价货币
 */
/** @returns {Promise<import('@/contracts/symbolConfig').QuoteCurrencyList>} */
export const getSupportedQuoteCurrencies = (enabledOnly = true) => {
  return requestData({
    url: '/symbol-config/quote-currencies',
    method: 'get',
    params: { enabledOnly }
  })
}

/**
 * 校验候选交易对是否可添加
 */
/** @param {string} symbol @param {string} quoteCurrency */
/** @returns {Promise<import('@/contracts/symbolConfig').SymbolValidationResult>} */
export const validateSymbolCandidate = (
  /** @type {string} */ symbol,
  /** @type {string} */ quoteCurrency
) => {
  return requestData({
    url: '/symbol-config/validate',
    method: 'post',
    data: { symbol, quoteCurrency }
  }).then((response) => parseSymbolObject(response, '交易对候选校验响应格式无效'))
}

/**
 * 批量导入候选交易对
 */
/** @param {string[]} symbols @param {{quoteCurrency?: string, isActive?: boolean, collectEnabled?: boolean}} options */
/** @returns {Promise<import('@/contracts/symbolConfig').SymbolBatchImportResult>} */
export const batchImportSymbolCandidates = (
  /** @type {string[]} */ symbols,
  /** @type {{quoteCurrency?: string, isActive?: boolean, collectEnabled?: boolean}} */ options = {}
) => {
  return requestData({
    url: '/symbol-config/batch-import',
    method: 'post',
    data: {
      symbols,
      quoteCurrency: options.quoteCurrency,
      isActive: options.isActive,
      collectEnabled: options.collectEnabled
    }
  }).then((response) => parseSymbolObject(response, '批量导入响应格式无效'))
}

/**
 * 设置候选交易对启用状态
 */
/** @param {string} symbol @param {boolean} enabled */
/** @returns {Promise<import('@/contracts/http').ApiResponse<string>>} */
export const updateCandidateSymbolStatus = (
  /** @type {string} */ symbol,
  /** @type {boolean} */ enabled
) => {
  return request({
    url: `/symbol-config/candidates/${encodeURIComponent(symbol)}/status`,
    method: 'patch',
    params: { enabled }
  })
}

/**
 * 管理员目录：全量交易对目录
 */
export const getAdminSymbolCatalog = (params = {}) => {
  return requestData({
    url: '/admin/symbols/catalog',
    method: 'get',
    params
  })
}

/**
 * 管理员目录：交易对校验
 */
/** @param {string} symbol @param {string} quoteCurrency */
export const validateAdminSymbol = (symbol, quoteCurrency) => {
  return requestData({
    url: '/admin/symbols/validate',
    method: 'post',
    data: { symbol, quoteCurrency }
  }).then((response) => parseSymbolObject(response, '管理员交易对校验响应格式无效'))
}

/**
 * 管理员目录：交易所交易对同步
 */
/** @returns {Promise<import('@/contracts/symbolConfig').SymbolCatalogSyncResult>} */
export const syncAdminSymbols = (payload = {}) => {
  return requestData({
    url: '/admin/symbols/sync',
    method: 'post',
    data: payload
  }).then(
    (response) =>
      /** @type {import('@/contracts/symbolConfig').SymbolCatalogSyncResult} */ (
        parseSymbolObject(response, '管理员交易对同步响应格式无效')
      )
  )
}
