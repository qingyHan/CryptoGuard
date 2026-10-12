/**
 * Transport-independent contracts for the frontend API boundary.
 * These declarations describe the backend envelope returned by the Axios
 * interceptor. The interceptor preserves the `{ code, message, data }`
 * envelope; individual APIs may explicitly unwrap it when their component
 * boundary requires a normalized value.
 */

/**
 * @template T
 * @typedef {Object} ApiResponse
 * @property {number} code
 * @property {T|null} data
 * @property {string|null} message
 */

/**
 * @template T
 * @typedef {Object} PageResult
 * @property {T[]} records
 * @property {number} total
 * @property {number} current
 * @property {number} size
 */

/**
 * @typedef {Object} ApiErrorShape
 * @property {number|null} status
 * @property {string|null} code
 * @property {string} message
 * @property {boolean} retryable
 */

/** @typedef {Pick<import('axios').AxiosRequestConfig, 'errorFeedback'>} RequestFeedbackOptions */

export {}
