import request from '@/utils/request'

const requestData = (config) => request(config).then((response) => response?.data ?? response)

/**
 * 交易对配置管理API
 */

/**
 * 获取所有启用的交易对
 */
export const getActiveSymbols = () => {
  return requestData({
    url: '/symbol-config/active',
    method: 'get'
  })
}

/**
 * 分页查询交易对配置
 */
export const querySymbolConfigs = (params) => {
  return requestData({
    url: '/symbol-config/page',
    method: 'get',
    params
  })
}

/**
 * 根据ID获取交易对配置
 */
export const getSymbolConfigById = (id) => {
  return requestData({
    url: `/symbol-config/${id}`,
    method: 'get'
  })
}

/**
 * 新增交易对配置
 */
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
export const deleteSymbolConfig = (id) => {
  return request({
    url: `/symbol-config/${id}`,
    method: 'delete'
  })
}

/**
 * 启用/禁用交易对
 */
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
export const getCollectableSymbols = () => {
  return requestData({
    url: '/symbol-config/collectable',
    method: 'get'
  })
}

/**
 * 获取候选交易对（来自交易所映射中心）
 */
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
export const validateSymbolCandidate = (symbol, quoteCurrency) => {
  return requestData({
    url: '/symbol-config/validate',
    method: 'post',
    data: { symbol, quoteCurrency }
  })
}

/**
 * 批量导入候选交易对
 */
export const batchImportSymbolCandidates = (symbols, options = {}) => {
  return requestData({
    url: '/symbol-config/batch-import',
    method: 'post',
    data: {
      symbols,
      quoteCurrency: options.quoteCurrency,
      isActive: options.isActive,
      collectEnabled: options.collectEnabled
    }
  })
}

/**
 * 设置候选交易对启用状态
 */
export const updateCandidateSymbolStatus = (symbol, enabled) => {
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
export const validateAdminSymbol = (symbol, quoteCurrency) => {
  return requestData({
    url: '/admin/symbols/validate',
    method: 'post',
    data: { symbol, quoteCurrency }
  })
}

/**
 * 管理员目录：交易所交易对同步
 */
export const syncAdminSymbols = (payload = {}) => {
  return requestData({
    url: '/admin/symbols/sync',
    method: 'post',
    data: payload
  })
}
