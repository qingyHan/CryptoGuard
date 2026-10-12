/**
 * @typedef {Object} MonitorServiceSnapshot
 * @property {string} [status]
 * @property {number} [runningJobs]
 */

/**
 * 监控总览是按服务名索引的开放快照；后端可能逐步增加服务字段。
 * @typedef {Object<string, MonitorServiceSnapshot>} DataFlowOverview
 */

export {}
/** @typedef {{[key: string]: unknown}} MonitorSnapshot */
/** @typedef {{timestamp?: string|number, value?: number, [key: string]: unknown}} MonitorTrendPoint */
/** @typedef {{status?: string, available?: boolean, qualityStatus?: string, updatedAt?: number|null, retrievedAt?: number, missingReason?: string|null, globalCoverage?: number, degradedSymbols?: number, healthySymbols?: number, activeSymbols?: number, expectedSources?: number, connectedSources?: string[], selectedSourceConnectivity?: Record<string, unknown>, [key: string]: unknown}} SourceHealth */
/** @typedef {{avgScore?: number, [key: string]: unknown}} DqSnapshot */
/** @typedef {{symbol?: string, source?: string, minSigma?: number, recentHours?: number, limit?: number, [key: string]: unknown}} DqSuspectQuery */
/** @typedef {{summary?: Record<string, unknown>, bySource?: Record<string, unknown>[], items?: Record<string, unknown>[], [key: string]: unknown}} DqSuspectSnapshot */

/** @param {unknown} response @returns {DqSuspectSnapshot} */
export function parseDqSuspectResponse(response) {
  const data =
    response && typeof response === 'object' && 'data' in response ? response.data : response
  if (!data || typeof data !== 'object' || Array.isArray(data))
    throw new Error('DQ 可疑事件响应无效结构')
  const value = /** @type {Record<string, unknown>} */ (data)
  if (
    !value.summary ||
    typeof value.summary !== 'object' ||
    Array.isArray(value.summary) ||
    !Array.isArray(value.bySource) ||
    !Array.isArray(value.items)
  ) {
    throw new Error('DQ 可疑事件响应无效结构')
  }
  if (
    [value.bySource, value.items].some((rows) =>
      rows.some((row) => !row || typeof row !== 'object' || Array.isArray(row))
    )
  ) {
    throw new Error('DQ 可疑事件响应无效结构')
  }
  return /** @type {DqSuspectSnapshot} */ (value)
}
