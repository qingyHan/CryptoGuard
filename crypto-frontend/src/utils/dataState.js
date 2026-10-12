/**
 * Shared server-data state contract.
 * Keep transport details out of views so every workspace can render the same
 * loading/empty/stale/degraded/error semantics.
 */
export const DATA_STATES = Object.freeze({
  LOADING: 'loading',
  SUCCESS: 'success',
  EMPTY: 'empty',
  STALE: 'stale',
  DEGRADED: 'degraded',
  ERROR: 'error',
  PERMISSION_DENIED: 'permission-denied'
})

/** @param {unknown} error */
export function isPermissionError(error) {
  if (!error || typeof error !== 'object') return false
  const status = 'status' in error ? error.status : undefined
  const response = 'response' in error ? error.response : undefined
  const httpStatus =
    response && typeof response === 'object' && 'status' in response ? response.status : undefined
  return status === 401 || status === 403 || httpStatus === 401 || httpStatus === 403
}

/**
 * @typedef {'loading'|'success'|'empty'|'stale'|'degraded'|'error'|'permission-denied'} DataStatus
 */

/**
 * @template T
 * @typedef {Object} DataState
 * @property {DataStatus} state
 * @property {T|null} data
 * @property {string|null} source
 * @property {number|null} updatedAt Unix epoch milliseconds; null means unknown.
 * @property {boolean} isStale
 * @property {string|null} errorCode
 * @property {boolean} retryable
 */

/** @template T @param {Partial<DataState<T>>} overrides @returns {DataState<T>} */
export const createDataState = (overrides = {}) => ({
  data: null,
  source: null,
  updatedAt: null,
  isStale: false,
  errorCode: null,
  retryable: false,
  ...overrides,
  state:
    overrides.state && Object.values(DATA_STATES).includes(overrides.state)
      ? /** @type {DataStatus} */ (overrides.state)
      : /** @type {DataStatus} */ (DATA_STATES.LOADING)
})

/**
 * @template T
 * @param {T|null} data
 * @param {{source?: string, updatedAt?: number, isStale?: boolean, degraded?: boolean,
 * errorCode?: string, permissionDenied?: boolean, retryable?: boolean}} options
 * @returns {DataState<T>}
 */
export const dataStateFromResponse = (data, options = {}) => {
  const hasData = Array.isArray(data) ? data.length > 0 : data != null
  const state = options.permissionDenied
    ? DATA_STATES.PERMISSION_DENIED
    : options.errorCode
      ? DATA_STATES.ERROR
      : options.isStale
        ? DATA_STATES.STALE
        : options.degraded
          ? DATA_STATES.DEGRADED
          : hasData
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY

  return createDataState({
    state,
    // Never retain restricted content in the shared presentation model.
    data: options.permissionDenied ? null : data,
    source: options.source ?? null,
    updatedAt: options.updatedAt ?? null,
    isStale: !options.permissionDenied && Boolean(options.isStale),
    errorCode: options.errorCode ?? null,
    retryable: !options.permissionDenied && Boolean(options.retryable)
  })
}
