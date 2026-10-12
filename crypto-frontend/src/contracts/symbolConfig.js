/**
 * Mirrors the backend SymbolConfigView, including nullable persistence fields.
 * @typedef {Object} SymbolConfig
 * @property {number} id
 * @property {string} symbol
 * @property {string} baseCurrency
 * @property {string} quoteCurrency
 * @property {string|null} displayName
 * @property {boolean|null} isActive
 * @property {boolean|null} collectEnabled
 * @property {number|null} minPrice
 * @property {number|null} maxPrice
 * @property {number|null} pricePrecision
 * @property {string|null} createdAt
 * @property {string|null} updatedAt
 */
/** @typedef {{current?: number, size?: number, symbol?: string, isActive?: boolean|null}} SymbolConfigQuery */
/** @typedef {{symbol: string, baseCurrency: string, quoteCurrency: string, displayName?: string|null, isActive?: boolean, collectEnabled?: boolean, minPrice?: number|null, maxPrice?: number|null, pricePrecision?: number|null}} SymbolConfigWrite */
/** @typedef {{records: SymbolConfig[], total: number, current?: number, size?: number, pages?: number}} SymbolConfigPage */
/** @typedef {{inserted: number, updated: number, skipped?: number}} SymbolCatalogSyncResult */
/** @typedef {{symbol: string, quoteCurrency?: string, exchangeCount?: number, exchanges?: string[], [key: string]: unknown}} SymbolCandidate */
/** @typedef {string[]} QuoteCurrencyList */
/** @typedef {{valid?: boolean, message?: string, [key: string]: unknown}} SymbolValidationResult */
/** @typedef {{inserted?: number, updated?: number, skipped?: number, [key: string]: unknown}} SymbolBatchImportResult */

export {}

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

/** @param {unknown} response @param {string} message @returns {unknown} */
const unwrap = (response, message) => {
  if (!isRecord(response) && !Array.isArray(response)) throw new Error(message)
  if (Array.isArray(response)) return response
  if ('code' in response && response.code !== 200) {
    throw Object.assign(new Error(message), { status: response.code })
  }
  return 'data' in response ? response.data : response
}

/** @param {unknown} response @returns {SymbolConfigPage} */
export function parseSymbolConfigPage(response) {
  const payload = unwrap(response, '交易对配置分页响应格式无效')
  if (
    !isRecord(payload) ||
    !Array.isArray(payload.records) ||
    payload.records.some((row) => !isRecord(row))
  ) {
    throw new Error('交易对配置分页响应格式无效')
  }
  const total = Number(payload.total)
  if (
    !['number', 'string'].includes(typeof payload.total) ||
    String(payload.total).trim() === '' ||
    !Number.isSafeInteger(total) ||
    total < 0
  ) {
    throw new Error('交易对配置分页响应格式无效')
  }
  return /** @type {SymbolConfigPage} */ (/** @type {unknown} */ ({ ...payload, total }))
}

/** @param {unknown} response @param {string} message @returns {unknown[]} */
export function parseSymbolArray(response, message) {
  const payload = unwrap(response, message)
  if (!Array.isArray(payload) || payload.some((item) => !isRecord(item))) throw new Error(message)
  return /** @type {unknown[]} */ (payload)
}

/** @param {unknown} response @param {string} message @returns {Record<string, unknown>} */
export function parseSymbolObject(response, message) {
  const payload = unwrap(response, message)
  if (!isRecord(payload)) throw new Error(message)
  return payload
}
