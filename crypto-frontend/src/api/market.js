import request from '@/utils/request'
import { devWarn } from '@/utils/devLog'

export {
  getDataFlowOverview,
  getKafkaStats,
  getFlinkJobs,
  getClickHouseStats,
  getRedisStats,
  getThroughputHistory,
  getLatency,
  getDq,
  getDqTrend,
  getSourceHealth,
  getSourceTrend
} from './monitor'

// 简单的内存缓存
const cache = new Map()
const CACHE_TTL = 5000 // 5秒缓存

const getCached = (key) => {
  const cached = cache.get(key)
  if (cached && Date.now() - cached.timestamp < CACHE_TTL) {
    return cached.data
  }
  return null
}

const setCache = (key, data) => {
  cache.set(key, { data, timestamp: Date.now() })
}

/**
 * 获取市场数据列表 - 返回所有交易对的完整行情数据
 * 带缓存和重试机制
 */
export const getMarketData = async (params) => {
  const cacheKey = `market_data_raw_${JSON.stringify(params || {})}`
  const cached = getCached(cacheKey)
  if (cached) {
    return Promise.resolve(cached)
  }

  try {
    const data = await request({
      url: '/market/data',
      method: 'get',
      params
    })
    setCache(cacheKey, data)
    return data
  } catch (error) {
    // 如果请求失败，返回缓存数据（如果有）
    if (cached) {
      devWarn('Market data request failed, using cached data')
      return cached
    }
    throw error
  }
}

/**
 * 获取市场数据列表（融合价格口径）
 */
export const getMarketList = async (params) => {
  const cacheKey = `market_data_list_${JSON.stringify(params || {})}`
  const cached = getCached(cacheKey)
  if (cached) {
    return Promise.resolve(cached)
  }

  try {
    const data = await request({
      url: '/market/list',
      method: 'get',
      params
    })
    setCache(cacheKey, data)
    return data
  } catch (error) {
    if (cached) {
      devWarn('Market data request failed, using cached data')
      return cached
    }
    throw error
  }
}

/**
 * 获取K线数据
 * 带错误处理和空数据返回
 */
export const getKlineData = async (symbol, interval, params) => {
  try {
    const data = await request({
      url: `/market/kline/${symbol}`,
      method: 'get',
      params: { interval, ...params },
      timeout: 15000
    })

    // 处理不同的响应格式
    if (data && data.data && Array.isArray(data.data)) {
      return {
        data: data.data,
        count: data.count ?? data.data.length,
        status: data.data.length ? 'OK' : 'EMPTY'
      }
    } else if (Array.isArray(data)) {
      return { data, count: data.length, status: data.length ? 'OK' : 'EMPTY' }
    }

    return { data: [], count: 0, status: 'EMPTY' }
  } catch (error) {
    devWarn(`Failed to get kline data for ${symbol}:`, error)
    return { data: [], count: 0, status: 'UNAVAILABLE', errorCode: 'market_data_unavailable' }
  }
}

export const getFundingRateHistory = (symbol, params = {}) => {
  return request({
    url: `/market/funding-rates/${encodeURIComponent(symbol)}`,
    method: 'get',
    params: {
      hours: 720,
      limit: 720,
      ...params
    }
  })
}

/**
 * 获取24小时统计数据
 */
export const get24hStats = (symbol) => {
  return request({
    url: `/market/24h/${symbol}`,
    method: 'get'
  })
}

/**
 * 获取市场概览统计
 */
export const getMarketOverview = () => {
  return request({
    url: '/market/overview',
    method: 'get'
  })
}

/**
 * 获取市场概览统计（融合口径）
 */
export const getMarketOverviewFused = () => {
  return request({
    url: '/market/overview',
    method: 'get'
  })
}

/**
 * 获取交易对列表
 */
export const getSymbolList = () => {
  return request({
    url: '/market/symbols',
    method: 'get'
  })
}

/**
 * 获取实时价格
 */
export const getRealTimePrice = (symbol) => {
  return request({
    url: `/market/price/${symbol}`,
    method: 'get'
  })
}

/**
 * 获取多源价格
 */
const normalizeSourcesParam = (sources) =>
  Array.isArray(sources) && sources.length > 0 ? sources.join(',') : undefined

export const getMarketPrice = (symbol, source = 'fused', sources = []) => {
  return request({
    url: '/market/price',
    method: 'get',
    params: { symbol, source, sources: normalizeSourcesParam(sources) }
  })
}

/**
 * 获取多源K线
 */
export const getMarketKline = (symbol, interval = '1m', source = 'fused', limit = 100) => {
  return request({
    url: '/market/kline',
    method: 'get',
    params: { symbol, interval, source, limit }
  })
}

/**
 * 获取多源价差
 */
export const getMarketSpread = (symbol, sources = []) => {
  return request({
    url: '/market/spread',
    method: 'get',
    params: { symbol, sources: normalizeSourcesParam(sources) }
  })
}
