import request from '@/utils/request'
import { devWarn } from '@/utils/devLog'
import { parseDqSuspectResponse } from '@/contracts/monitor'

/** @param {Record<string, unknown>} config @param {'object'|'array'} shape */
const requestData = (config, shape = 'object') =>
  request(config).then((response) => {
    // 概览返回裸对象，其余接口使用业务信封；受控错误不能成为成功快照。
    if (response && typeof response === 'object' && 'code' in response && response.code !== 200) {
      throw Object.assign(new Error('监控请求未成功'), { status: response.code })
    }
    const payload =
      response && typeof response === 'object' && 'data' in response ? response.data : response
    if (
      !payload ||
      typeof payload !== 'object' ||
      (shape === 'array' ? !Array.isArray(payload) : Array.isArray(payload))
    ) {
      throw new Error('监控概览接口返回空数据或无效结构')
    }
    if (
      shape === 'array' &&
      payload.some(
        (/** @type {unknown} */ item) => !item || typeof item !== 'object' || Array.isArray(item)
      )
    ) {
      throw new Error('监控趋势接口返回无效数据点')
    }
    return payload
  })

/** @param {string[]} sources */
const normalizeSourcesParam = (sources) =>
  Array.isArray(sources) && sources.length > 0 ? sources.join(',') : undefined

/** @param {unknown} limit @returns {number} */
const normalizeTrendLimit = (limit) => {
  const numeric = Number(limit)
  return Number.isSafeInteger(numeric) && numeric > 0 ? Math.min(numeric, 1200) : 60
}

/** @param {import('@/contracts/monitor').DqSuspectQuery} params */
const normalizeSuspectParams = (params) => ({
  ...params,
  minSigma: Number.isFinite(Number(params.minSigma))
    ? Math.max(0, Math.min(Number(params.minSigma), 100))
    : 0,
  recentHours: Number.isSafeInteger(Number(params.recentHours))
    ? Math.max(1, Math.min(Number(params.recentHours), 168))
    : 24,
  limit: Number.isSafeInteger(Number(params.limit))
    ? Math.max(10, Math.min(Number(params.limit), 500))
    : 120
})

/**
 * 获取数据流监控概览
 */
/** @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<import('@/contracts/monitor').DataFlowOverview>} */
export const getDataFlowOverview = async (options = {}) => {
  try {
    const data = await requestData({
      ...options,
      url: '/monitor/overview',
      method: 'get',
      timeout: 10000
    })

    if (!data || typeof data !== 'object') {
      throw new Error('监控概览接口返回空数据')
    }

    return data
  } catch (error) {
    devWarn('Failed to get data flow overview:', error)
    throw error
  }
}

/** @returns {Promise<import('@/contracts/monitor').MonitorSnapshot>} */
export const getKafkaStats = () =>
  requestData({
    url: '/monitor/kafka/stats',
    method: 'get'
  })

/** @returns {Promise<import('@/contracts/monitor').MonitorSnapshot>} */
export const getFlinkJobs = () =>
  requestData({
    url: '/monitor/flink/jobs',
    method: 'get'
  })

/** @returns {Promise<import('@/contracts/monitor').MonitorSnapshot>} */
export const getClickHouseStats = () =>
  requestData({
    url: '/monitor/clickhouse/stats',
    method: 'get'
  })

/** @returns {Promise<import('@/contracts/monitor').MonitorSnapshot>} */
export const getRedisStats = () =>
  requestData({
    url: '/monitor/redis/stats',
    method: 'get'
  })

export const getThroughputHistory = () =>
  requestData({
    url: '/monitor/throughput',
    method: 'get'
  })

export const getLatency = () =>
  requestData({
    url: '/monitor/latency',
    method: 'get'
  })

/** @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<import('@/contracts/monitor').DqSnapshot>} */
export const getDq = (options = {}) =>
  requestData({
    ...options,
    url: '/monitor/dq',
    method: 'get'
  })

/** @param {number} [limit] @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<import('@/contracts/monitor').MonitorTrendPoint[]>} */
export const getDqTrend = (limit = 60, options = {}) =>
  requestData(
    {
      ...options,
      url: '/monitor/dq/trend',
      method: 'get',
      params: { limit: normalizeTrendLimit(limit) }
    },
    'array'
  )

/** @returns {Promise<import('@/contracts/monitor').SourceHealth>} */
/** @param {string[]} [sources] @param {import('@/contracts/http').RequestFeedbackOptions} [options] */
export const getSourceHealth = (sources = [], options = {}) =>
  requestData({
    ...options,
    url: '/monitor/sources',
    method: 'get',
    params: { sources: normalizeSourcesParam(sources) }
  })

/** @param {number} [limit] @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<import('@/contracts/monitor').MonitorTrendPoint[]>} */
export const getSourceTrend = (limit = 60, options = {}) =>
  requestData(
    {
      ...options,
      url: '/monitor/sources/trend',
      method: 'get',
      params: { limit: normalizeTrendLimit(limit) }
    },
    'array'
  )

/** @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<Record<string, unknown>>} */
export const getReleaseGate = (options = {}) =>
  requestData({
    ...options,
    url: '/monitor/release-gate',
    method: 'get'
  })

// 跨源可疑事件（CrossSourceValidator 交叉证伪产出）
/** @param {import('@/contracts/monitor').DqSuspectQuery} params @returns {Promise<import('@/contracts/monitor').DqSuspectSnapshot>} */
export const getDqSuspectEvents = (params = {}) =>
  requestData({
    url: '/monitor/dq/suspect',
    method: 'get',
    params: normalizeSuspectParams(params)
  }).then(parseDqSuspectResponse)
