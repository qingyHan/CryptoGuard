/** @typedef {import('./http').ApiResponse<AuthenticationData>} AuthenticationResponse */
/** @typedef {import('./http').ApiResponse<null>} LogoutResponse */

/**
 * @typedef {Object} UserProfile
 * @property {number} userId
 * @property {string} username
 * @property {string|null|undefined} displayName
 * @property {string[]} roles
 */

/**
 * @typedef {Object} AuthenticationData
 * @property {string} accessToken
 * @property {UserProfile|null|undefined} user
 * @property {boolean|undefined} demo
 */

/**
 * @typedef {Object} RegisterAccountInput
 * @property {string} username
 * @property {string} password
 * @property {string|undefined} email
 * @property {string|undefined} displayName
 */

export {}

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

/** @param {unknown} response @returns {AuthenticationData} */
export function parseAuthenticationResponse(response) {
  const payload = unwrap(response, '认证响应格式无效')
  if (
    !isRecord(payload) ||
    typeof payload.accessToken !== 'string' ||
    !payload.accessToken.trim()
  ) {
    throw new Error('认证响应格式无效')
  }
  return /** @type {AuthenticationData} */ (payload)
}

/** @param {unknown} response @returns {UserProfile} */
export function parseUserProfileResponse(response) {
  const payload = unwrap(response, '用户信息响应格式无效')
  if (
    !isRecord(payload) ||
    !Number.isFinite(payload.userId) ||
    typeof payload.username !== 'string'
  ) {
    throw new Error('用户信息响应格式无效')
  }
  return /** @type {UserProfile} */ (payload)
}
