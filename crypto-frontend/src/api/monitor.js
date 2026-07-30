import request from '@/utils/request'
import { devWarn } from '@/utils/devLog'

const normalizeSourcesParam = (sources) =>
  Array.isArray(sources) && sources.length > 0 ? sources.join(',') : undefined

/**
 * 获取数据流监控概览
 */
export const getDataFlowOverview = async () => {
  try {
    const data = await request({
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

export const getKafkaStats = () =>
  request({
    url: '/monitor/kafka/stats',
    method: 'get'
  })

export const getFlinkJobs = () =>
  request({
    url: '/monitor/flink/jobs',
    method: 'get'
  })

export const getClickHouseStats = () =>
  request({
    url: '/monitor/clickhouse/stats',
    method: 'get'
  })

export const getRedisStats = () =>
  request({
    url: '/monitor/redis/stats',
    method: 'get'
  })

export const getThroughputHistory = () =>
  request({
    url: '/monitor/throughput',
    method: 'get'
  })

export const getLatency = () =>
  request({
    url: '/monitor/latency',
    method: 'get'
  })

export const getDq = () =>
  request({
    url: '/monitor/dq',
    method: 'get'
  })

export const getDqTrend = (limit = 60) =>
  request({
    url: '/monitor/dq/trend',
    method: 'get',
    params: { limit }
  })

export const getSourceHealth = (sources = []) =>
  request({
    url: '/monitor/sources',
    method: 'get',
    params: { sources: normalizeSourcesParam(sources) }
  })

export const getSourceTrend = (limit = 60) =>
  request({
    url: '/monitor/sources/trend',
    method: 'get',
    params: { limit }
  })

export const getReleaseGate = () =>
  request({
    url: '/monitor/release-gate',
    method: 'get'
  })

// [P5-A7] 跨源可疑事件（CrossSourceValidator 交叉证伪产出）
export const getDqSuspectEvents = (params = {}) =>
  request({
    url: '/monitor/dq/suspect',
    method: 'get',
    params
  })
