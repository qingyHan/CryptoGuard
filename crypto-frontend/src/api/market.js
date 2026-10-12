import request from '@/utils/request'
import { devWarn } from '@/utils/devLog'
import {
  parseFundingRateResponse,
  parseMarketKlineResponse,
  parseMarketObject
} from '@/contracts/market'
import { dataStateFromResponse } from '@/utils/dataState'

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
const MAX_CACHE_ENTRIES = 256

/** @param {string} key */
const getCached = (key) => {
  const cached = cache.get(key)
  if (cached && Date.now() - cached.timestamp < CACHE_TTL) {
    return cached.data
  }
  if (cached) cache.delete(key)
  return null
}

/** @param {string} key */
const getStaleCached = (key) => cache.get(key)?.data ?? null

/** @param {string} key @param {unknown} data */
const setCache = (key, data) => {
  if (cache.size >= MAX_CACHE_ENTRIES && !cache.has(key)) {
    const oldestKey = cache.keys().next().value
    if (oldestKey !== undefined) cache.delete(oldestKey)
  }
  cache.set(key, { data, timestamp: Date.now() })
}

/**
 * 获取市场数据列表 - 返回所有交易对的完整行情数据
 * 带缓存和重试机制
 */
/** @param {Record<string, string|number|boolean>|undefined} params */
export const getMarketData = async (params) => {
  const cacheKey = `market_data_raw_${JSON.stringify(params || {})}`
  const staleCached = getStaleCached(cacheKey)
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
    if (staleCached) {
      devWarn('Market data request failed, using cached data')
      return staleCached
    }
    throw error
  }
}

/**
 * 获取市场数据列表（融合价格口径）
 */
/** @param {Record<string, string|number|boolean>|undefined} [params] @param {import('@/contracts/http').RequestFeedbackOptions} [options] */
export const getMarketList = (params, options = {}) =>
  request({
    ...options,
    url: '/market/list',
    method: 'get',
    params
  }).then((response) => {
    const rawResponse = /** @type {unknown} */ (response)
    if (
      rawResponse &&
      typeof rawResponse === 'object' &&
      'code' in rawResponse &&
      rawResponse.code !== 200
    ) {
      throw Object.assign(new Error('市场数据请求未成功'), { status: rawResponse.code })
    }
    const payload =
      rawResponse && typeof rawResponse === 'object'
        ? /** @type {{data?: unknown, records?: unknown, list?: unknown}} */ (rawResponse)
        : null
    const rows = Array.isArray(payload?.data)
      ? payload.data
      : Array.isArray(payload?.records)
        ? payload.records
        : Array.isArray(payload?.list)
          ? payload.list
          : Array.isArray(response)
            ? rawResponse
            : null
    if (!rows) throw new Error('市场数据响应格式无效')
    return /** @type {import('@/contracts/market').MarketTicker[]} */ (rows)
  })

/**
 * 获取K线数据
 * 带错误处理和空数据返回
 * @param {string} symbol
 * @param {string} interval
 * @param {Record<string, string|number|boolean>|undefined} [params]
 * @returns {Promise<import('@/contracts/market').KlineResult>}
 */
export const getKlineData = async (symbol, interval, params) => {
  try {
    const data = await request({
      url: `/market/kline/${encodeURIComponent(symbol)}`,
      method: 'get',
      params: { interval, ...params },
      timeout: 15000
    })

    // 处理不同的响应格式
    let payload = /** @type {unknown} */ (data)
    if (payload && typeof payload === 'object' && 'code' in payload) {
      if (payload.code !== 200)
        throw Object.assign(new Error('K 线请求未成功'), { status: payload.code })
      payload = 'data' in payload ? payload.data : null
    }
    if (
      payload &&
      typeof payload === 'object' &&
      'data' in payload &&
      Array.isArray(payload.data)
    ) {
      const rows = /** @type {import('@/contracts/market').KlineRow[]} */ (payload.data)
      const count =
        'count' in payload && typeof payload.count === 'number' ? payload.count : rows.length
      return {
        data: rows,
        count,
        status: rows.length ? 'OK' : 'EMPTY',
        dataState: dataStateFromResponse(rows, { source: 'api' })
      }
    } else if (Array.isArray(payload)) {
      return {
        data: payload,
        count: payload.length,
        status: payload.length ? 'OK' : 'EMPTY',
        dataState: dataStateFromResponse(payload, { source: 'api' })
      }
    }

    return {
      data: [],
      count: 0,
      status: 'UNAVAILABLE',
      errorCode: 'invalid_market_response',
      dataState: dataStateFromResponse(null, {
        source: 'api',
        errorCode: 'invalid_market_response'
      })
    }
  } catch (error) {
    devWarn(`Failed to get kline data for ${symbol}:`, error)
    const errorRecord =
      error && typeof error === 'object'
        ? /** @type {{status?: number, response?: {status?: number}}} */ (error)
        : null
    const status = errorRecord?.response?.status ?? errorRecord?.status ?? null
    const permissionDenied = status === 401 || status === 403
    const errorCode = permissionDenied ? 'market_access_denied' : 'market_data_unavailable'
    return {
      data: [],
      count: 0,
      status: 'UNAVAILABLE',
      errorCode,
      dataState: dataStateFromResponse(null, {
        source: 'api',
        errorCode,
        permissionDenied,
        retryable: status == null || status === 408 || status === 429 || status >= 500
      })
    }
  }
}

/** @returns {Promise<import('@/contracts/market').FundingRateResult>} */
/** @param {string} symbol @param {Record<string, string|number|boolean>} [params] @param {import('@/contracts/http').RequestFeedbackOptions} [options] */
export const getFundingRateHistory = (symbol, params = {}, options = {}) => {
  return request({
    ...options,
    url: `/market/funding-rates/${encodeURIComponent(symbol)}`,
    method: 'get',
    params: {
      hours: 720,
      limit: 720,
      ...params
    }
  }).then(parseFundingRateResponse)
}

/**
 * 获取24小时统计数据
 */
/** @param {string} symbol */
export const get24hStats = (symbol) => {
  return request({
    url: `/market/24h/${encodeURIComponent(symbol)}`,
    method: 'get'
  }).then((response) => parseMarketObject(response, '24 小时行情响应格式无效'))
}

/**
 * 获取市场概览统计
 */
export const getMarketOverview = () => {
  return request({
    url: '/market/overview',
    method: 'get'
  }).then((response) => parseMarketObject(response, '市场概览响应格式无效'))
}

/**
 * 获取市场概览统计（融合口径）
 */
export const getMarketOverviewFused = () => {
  return getMarketOverview()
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
/** @param {string} symbol */
export const getRealTimePrice = (symbol) => {
  return request({
    url: `/market/price/${encodeURIComponent(symbol)}`,
    method: 'get'
  }).then((response) => parseMarketObject(response, '实时价格响应格式无效'))
}

/**
 * 获取多源价格
 */
/** @param {string[]} sources */
const normalizeSourcesParam = (sources) =>
  Array.isArray(sources) && sources.length > 0 ? sources.join(',') : undefined

/** @returns {Promise<import('@/contracts/market').FusedPriceResult>} */
/** @param {string} symbol @param {string} source @param {string[]} sources @param {import('@/contracts/http').RequestFeedbackOptions} [options] */
export const getMarketPrice = (symbol, source = 'fused', sources = [], options = {}) => {
  return request({
    ...options,
    url: '/market/price',
    method: 'get',
    params: { symbol, source, sources: normalizeSourcesParam(sources) }
  }).then((response) => parseMarketObject(response, '多源价格响应格式无效'))
}

/**
 * 获取多源K线
 */
/** @param {string} symbol @param {string} interval @param {string} source @param {number} limit @param {import('@/contracts/http').RequestFeedbackOptions} [options] */
export const getMarketKline = (
  symbol,
  interval = '1m',
  source = 'fused',
  limit = 100,
  options = {}
) => {
  return request({
    ...options,
    url: '/market/kline',
    method: 'get',
    params: { symbol, interval, source, limit }
  }).then(parseMarketKlineResponse)
}

/**
 * 获取多源价差
 */
/** @param {string} symbol @param {string[]} sources */
export const getMarketSpread = (symbol, sources = []) => {
  return request({
    url: '/market/spread',
    method: 'get',
    params: { symbol, sources: normalizeSourcesParam(sources) }
  }).then((response) => parseMarketObject(response, '多源价差响应格式无效'))
}
