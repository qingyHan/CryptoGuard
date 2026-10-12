/** @typedef {{usedBytes?: number, totalBytes?: number, usageRate?: number, storageRisk?: Record<string, unknown>, [key: string]: unknown}} StorageOverview */
/** @typedef {{ts?: string|number, usedBytes?: number, totalBytes?: number, [key: string]: unknown}} StorageUsagePoint */
/** @typedef {{id?: string|number, layer?: string, ttlDays?: number, compressCodec?: string, archiveEnabled?: number, activeWindow?: string, enabled?: number, updatedBy?: number, updatedAt?: string, createdAt?: string, [key: string]: unknown}} LifecyclePolicy */
/** @typedef {{policyId?: string|number, dryRun?: boolean, [key: string]: unknown}} LifecycleJobRequest */
/** @typedef {{id?: string|number, jobId?: string, jobType?: string, triggerMode?: string, status?: string, startAt?: string, endAt?: string, bytesBefore?: number, bytesAfter?: number, reclaimedBytes?: number, errorSummary?: string, createdBy?: number, createdAt?: string, updatedAt?: string, [key: string]: unknown}} LifecycleJob */
export {}

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

/** @param {unknown} response @param {string} message @returns {unknown} */
const unwrap = (response, message) => {
  if (Array.isArray(response)) return response
  if (!isRecord(response)) throw new Error(message)
  if ('code' in response && response.code !== 200) {
    throw Object.assign(new Error(message), { status: response.code })
  }
  return 'data' in response ? response.data : response
}

/** @param {unknown} response @param {string} message @returns {unknown[]} */
const parseArray = (response, message) => {
  const payload = unwrap(response, message)
  if (!Array.isArray(payload) || payload.some((item) => !isRecord(item))) throw new Error(message)
  return payload
}

/** @param {unknown} response @returns {StorageOverview} */
export const parseStorageOverview = (response) => {
  const payload = unwrap(response, '存储概览响应格式无效')
  if (!isRecord(payload)) throw new Error('存储概览响应格式无效')
  return /** @type {StorageOverview} */ (payload)
}

/** @param {unknown} response @returns {StorageUsagePoint[]} */
export const parseStorageUsageTrend = (response) =>
  /** @type {StorageUsagePoint[]} */ (parseArray(response, '存储趋势响应格式无效'))
/** @param {unknown} response @returns {LifecyclePolicy[]} */
export const parseLifecyclePolicies = (response) =>
  /** @type {LifecyclePolicy[]} */ (parseArray(response, '生命周期策略响应格式无效'))
/** @param {unknown} response @returns {LifecyclePolicy} */
export const parseLifecyclePolicy = (response) => {
  const payload = unwrap(response, '生命周期策略响应格式无效')
  if (!isRecord(payload)) throw new Error('生命周期策略响应格式无效')
  return /** @type {LifecyclePolicy} */ (payload)
}
/** @param {unknown} response @returns {LifecycleJob} */
export const parseLifecycleJob = (response) => {
  const payload = unwrap(response, '生命周期任务响应格式无效')
  if (!isRecord(payload)) throw new Error('生命周期任务响应格式无效')
  return /** @type {LifecycleJob} */ (payload)
}
