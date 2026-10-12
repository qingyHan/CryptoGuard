/** @typedef {{openTime?: string|number, timestamp?: string|number, time?: string|number, open?: number|string, high?: number|string, low?: number|string, close?: number|string, volume?: number|string}} KlineRow */
/** @typedef {{data: KlineRow[], count: number, status: 'OK'|'EMPTY'|'UNAVAILABLE', errorCode?: string, dataState: import('../utils/dataState').DataState<KlineRow[]|null>}} KlineResult */
/** @typedef {{symbol?: string, price?: number|string, change24h?: number|string, changePercent24h?: number|string, volume24h?: number|string, timestamp?: string|number}} MarketTicker */
/** @typedef {{symbol: string, latest: Record<string, unknown>|null, history: Record<string, unknown>[], count: number, provenance: 'OBSERVED'|'NO_SAMPLE'}} FundingRateResult */
/** @typedef {{status?: string, score?: number|string|null, windowEnd?: number|string, evaluatedAt?: number|string, maxAgeMs?: number|string, effectiveFactor?: number|string}} RollingTrustSnapshot */
/** @typedef {{price?: number|string, quoteOrigin?: 'FUSED_SNAPSHOT'|'SOURCE_SNAPSHOT'|'HISTORICAL_KLINE'|'UNKNOWN', timestamp?: string|number, sourcePrices?: Record<string, number|string>, sourceWeights?: Record<string, number|string>, sourceRollingTrust?: Record<string, RollingTrustSnapshot>, confidence?: number|string|null, sourceCoverage?: number|string, selectedSourceCount?: number|string, connectedSourceCount?: number|string}} FusedPriceResult */

import { parseFiniteNumber } from '../utils/formatters'

/**
 * 仅解释融合快照生成时的资格，不将历史快照冒充当前实时评分。
 * @param {unknown} value
 */
export function parseRollingTrustSnapshot(value) {
  const raw = isRecord(value) ? value : {}
  const score = parseFiniteNumber(raw.score)
  const windowEnd = parseFiniteNumber(raw.windowEnd)
  const evaluatedAt = parseFiniteNumber(raw.evaluatedAt)
  const maxAgeMs = parseFiniteNumber(raw.maxAgeMs)
  const effectiveFactor = parseFiniteNumber(raw.effectiveFactor)
  const validTimes =
    windowEnd !== null &&
    Number.isSafeInteger(windowEnd) &&
    windowEnd > 0 &&
    evaluatedAt !== null &&
    Number.isSafeInteger(evaluatedAt) &&
    evaluatedAt > 0 &&
    maxAgeMs !== null &&
    Number.isSafeInteger(maxAgeMs) &&
    maxAgeMs > 0
  const current =
    raw.status === 'CURRENT' &&
    validTimes &&
    windowEnd <= evaluatedAt &&
    evaluatedAt - windowEnd <= maxAgeMs &&
    score !== null &&
    score >= 0 &&
    score <= 1 &&
    effectiveFactor === score
  const degraded = ['MISSING', 'INVALID', 'FUTURE', 'STALE', 'ERROR'].includes(String(raw.status))
  return {
    status: current ? 'CURRENT' : degraded ? String(raw.status) : 'UNKNOWN',
    score: current ? score : null,
    evaluatedAt:
      evaluatedAt !== null && Number.isSafeInteger(evaluatedAt) && evaluatedAt > 0
        ? evaluatedAt
        : null,
    effectiveFactor: current ? score : degraded && effectiveFactor === 1 ? 1 : null
  }
}

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

/** @param {unknown} response @param {string} message @returns {Record<string, unknown>} */
export function parseMarketObject(response, message = '行情对象响应格式无效') {
  if (!isRecord(response)) throw new Error(message)
  if ('code' in response && response.code !== 200) {
    throw Object.assign(new Error(message), { status: response.code })
  }
  const payload = 'data' in response ? response.data : response
  if (!isRecord(payload)) throw new Error(message)
  return payload
}

/** @param {unknown} response @returns {Record<string, unknown>} */
export function parseMarketKlineResponse(response) {
  const payload = parseMarketObject(response, '多源 K 线响应格式无效')
  if (!Array.isArray(payload.data)) throw new Error('多源 K 线响应格式无效')
  if ('count' in payload && !Number.isSafeInteger(payload.count)) {
    throw new Error('多源 K 线响应格式无效')
  }
  return payload
}

/** @param {unknown} response @returns {FundingRateResult} */
export function parseFundingRateResponse(response) {
  const payload = parseMarketObject(response, '资金费率响应格式无效')
  const count = /** @type {unknown} */ (payload.count)
  const provenance = /** @type {unknown} */ (payload.provenance)
  const validCount = Number.isSafeInteger(count) ? /** @type {number} */ (count) : null
  if (
    typeof payload.symbol !== 'string' ||
    !Array.isArray(payload.history) ||
    payload.history.some((/** @type {unknown} */ item) => !isRecord(item)) ||
    validCount === null ||
    validCount < 0 ||
    (provenance !== 'OBSERVED' && provenance !== 'NO_SAMPLE')
  ) {
    throw new Error('资金费率响应格式无效')
  }
  // Java NON_NULL 会省略无样本时的 latest；只有完整空样本合同才允许补为 null。
  const empty = provenance === 'NO_SAMPLE'
  if (
    validCount !== payload.history.length ||
    (empty
      ? validCount !== 0 || payload.latest != null
      : validCount === 0 || !isRecord(payload.latest))
  ) {
    throw new Error('资金费率响应格式无效')
  }
  return /** @type {FundingRateResult} */ ({ ...payload, latest: empty ? null : payload.latest })
}
