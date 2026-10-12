/** @typedef {'PRICE_SPIKE'|'PRICE_DROP'|'VOLUME_ANOMALY'|'WHALE_TRADE'|'PRICE_ALERT'|'VOLUME_ALERT'|'WHALE_ALERT'|'VOLATILITY_ALERT'|string} StrategyType */
/** @typedef {{strategyName: string, strategyType: StrategyType, symbols: string, parameters: Record<string, unknown>, description?: string, enabled: boolean}} StrategyWrite */
/** @typedef {{id?: number|string, strategyName?: string, strategyType?: StrategyType, symbols?: string, parameters?: Record<string, unknown>|string|null, description?: string, enabled?: boolean|number|string, [key: string]: unknown}} StrategyRecord */
/** @typedef {{data?: StrategyRecord[]|{records?: StrategyRecord[]}, [key: string]: unknown}} StrategyListResponse */
/** @typedef {{data?: StrategyRecord, [key: string]: unknown}} StrategyDetailResponse */
/** @typedef {{data?: StrategyRecord, [key: string]: unknown}} StrategyMutationResponse */
/** @typedef {{data?: null, [key: string]: unknown}} StrategyActionResponse */
/** @typedef {{data?: Record<string, unknown>, [key: string]: unknown}} StrategyStatisticsResponse */

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

/** @param {unknown} response @param {string} message @returns {unknown} */
const unwrap = (response, message) => {
  if (!isRecord(response)) throw new Error(message)
  if ('code' in response && response.code !== 200) {
    throw Object.assign(new Error(message), { status: response.code })
  }
  return 'data' in response ? response.data : response
}

/** @param {unknown} item @returns {StrategyRecord} */
const normalizeRecord = (item) => {
  if (!isRecord(item)) throw new Error('策略记录响应格式无效')
  const record = { ...item }
  if (typeof record.parameters === 'string') {
    try {
      record.parameters = JSON.parse(record.parameters)
    } catch {
      throw new Error('策略参数响应格式无效')
    }
  }
  if (record.parameters == null) record.parameters = {}
  if (!isRecord(record.parameters)) throw new Error('策略参数响应格式无效')
  if ('enabled' in record)
    record.enabled = record.enabled === true || record.enabled === 1 || record.enabled === '1'
  return record
}

/** @param {unknown} response @returns {StrategyRecord[]} */
export function parseStrategiesResponse(response) {
  const payload = unwrap(response, '策略列表响应格式无效')
  const rows = Array.isArray(payload)
    ? payload
    : isRecord(payload) && Array.isArray(payload.records)
      ? payload.records
      : null
  if (!rows) throw new Error('策略列表响应格式无效')
  return rows.map(normalizeRecord)
}

/** @param {unknown} response @returns {StrategyRecord|Record<string, unknown>} */
export function parseStrategyObjectResponse(response) {
  const payload = unwrap(response, '策略对象响应格式无效')
  return normalizeRecord(payload)
}

/** @param {unknown} response @returns {StrategyActionResponse} */
export function parseStrategyActionResponse(response) {
  unwrap(response, '策略操作响应格式无效')
  return /** @type {StrategyActionResponse} */ (response)
}

export {}
