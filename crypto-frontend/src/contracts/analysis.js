/** @typedef {{symbol: string}} AnalysisSymbolQuery */
/** @typedef {{symbol: string, period?: number, hours?: number, window?: number}} AnalysisWindowQuery */
/** @typedef {{symbols: string[], hours?: number}} AnalysisSymbolsQuery */
/** @typedef {{[key: string]: unknown}} AnalysisResponse */
export {}

/**
 * Validated container/state fields. Unlisted business fields remain unknown.
 * @typedef {Record<string, unknown> & {
 * active?: boolean, forceLoadShedding?: boolean, pauseExchange?: boolean,
 * ready?: boolean, remediationActive?: boolean, collectorReachable?: boolean,
 * collectorCommandObserved?: boolean, collectorCompliant?: boolean,
 * suppressedSymbols?: string[], expectedSuppressedSymbols?: string[],
 * observedActiveSymbols?: string[], reasons?: string[]
 * }} DqState
 * @typedef {DqState & {
 * items?: Record<string, unknown>[], topReasons?: Record<string, unknown>[],
 * lifecycleHistory?: Record<string, unknown>[], remediationHistory?: Record<string, unknown>[],
 * manualOverrideHistory?: Record<string, unknown>[], acknowledgementHistory?: Record<string, unknown>[],
 * summary?: DqState, incident?: DqState, remediation?: DqState,
 * manualOverride?: DqState, acknowledgement?: DqState,
 * observedDqRemediation?: DqState, gapReport?: DqState
 * }} DqResponse
 */

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isDqRecord = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

/** @param {Record<string, unknown>} record */
function validateDqState(record) {
  for (const field of [
    'active',
    'forceLoadShedding',
    'pauseExchange',
    'ready',
    'remediationActive',
    'collectorReachable',
    'collectorCommandObserved',
    'collectorCompliant'
  ]) {
    if (field in record && typeof record[field] !== 'boolean') {
      throw new Error(`DQ 响应格式无效：${field}`)
    }
  }
  for (const field of [
    'suppressedSymbols',
    'expectedSuppressedSymbols',
    'observedActiveSymbols',
    'reasons'
  ]) {
    const value = record[field]
    if (
      field in record &&
      (!Array.isArray(value) || value.some((item) => typeof item !== 'string'))
    ) {
      throw new Error(`DQ 响应格式无效：${field}`)
    }
  }
}

/** Validate DQ object responses before views can interpret them as success.
 * @param {unknown} response
 * @returns {DqResponse}
 */
export function parseDqResponse(response) {
  let data = response
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error('DQ 请求未成功'), { status: response.code })
    }
    data = 'data' in response ? response.data : response
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) {
    throw new Error('DQ 响应格式无效')
  }
  const record = /** @type {Record<string, unknown>} */ (data)
  validateDqState(record)
  for (const field of [
    'items',
    'topReasons',
    'lifecycleHistory',
    'remediationHistory',
    'manualOverrideHistory',
    'acknowledgementHistory'
  ]) {
    const value = record[field]
    if (field in record && (!Array.isArray(value) || value.some((item) => !isDqRecord(item)))) {
      throw new Error(`DQ 响应格式无效：${field}`)
    }
  }
  for (const field of [
    'summary',
    'incident',
    'remediation',
    'manualOverride',
    'acknowledgement',
    'observedDqRemediation',
    'gapReport'
  ]) {
    if (!(field in record)) continue
    const value = record[field]
    if (!isDqRecord(value)) throw new Error(`DQ 响应格式无效：${field}`)
    validateDqState(value)
  }
  return /** @type {DqResponse} */ (record)
}
/**
 * Validate model analysis envelopes while preserving governance metadata.
 * @param {unknown} response
 * @returns {Record<string, unknown>}
 */
export function parseModelAnalysisEnvelope(response) {
  let payload = response
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error('模型分析请求未成功'), { status: response.code })
    }
    payload = 'data' in response ? response.data : response
  }
  /** @type {Record<string, unknown>|null} */
  const record =
    payload && typeof payload === 'object' && !Array.isArray(payload)
      ? /** @type {Record<string, unknown>} */ (payload)
      : null
  /** @type {unknown} */
  const items = record?.items
  if (
    !record ||
    !Array.isArray(items) ||
    items.some((item) => !item || typeof item !== 'object' || Array.isArray(item))
  ) {
    throw new Error('模型分析响应格式无效')
  }
  return record
}
