import { ApiError, type ApiErrorKind } from './api-error'

const FAILURE_TEXT: Readonly<Record<ApiErrorKind, string>> = {
  unauthorized: '登录已过期',
  forbidden: '无权访问',
  'rate-limited': '请求过于频繁',
  'not-found': '服务没有这项数据',
  business: '服务拒绝了请求',
  server: '服务内部错误',
  network: '网络不可达',
  timeout: '请求超时',
  aborted: '请求已取消',
  contract: '返回的数据无法识别',
}

/**
 * The backend's code for «the token revocation store is down» (503, FR-50): the session is kept and
 * the request can be tried again; it is not a sign-in that ended.
 */
const AUTH_BACKEND_UNAVAILABLE = 20_003

/** Why a read failed, in a few words fit for a status line; never the backend's own message. */
export const failureText = (error: unknown): string => {
  if (!(error instanceof ApiError)) return '读取失败'
  if (error.code === AUTH_BACKEND_UNAVAILABLE) return '认证服务暂不可用，登录仍保留，稍后会自动重试'
  return FAILURE_TEXT[error.kind]
}

const BUSINESS_STATUSES: ReadonlySet<number> = new Set([200, 400, 409, 422])

/** A field-validation message names the field first (「username: 用户名长度…」): people read the rest. */
const FIELD_PREFIX = /^[A-Za-z_][\w.[\]]*:\s*/

/**
 * The backend's own words for a business rule it enforced (an invalid pair, a taken name), which it
 * writes for people, without the field name it puts first. Only a business refusal has them: other
 * failures carry method names, content types or stack details, never shown.
 */
export function businessMessage(error: unknown): string | undefined {
  if (!(error instanceof ApiError) || error.kind !== 'business' || error.serverMessage === undefined) return undefined
  // A rule refused (400, 409, 422, or an error code in a 200 body); not a protocol mismatch such as 405 or 415.
  if (error.status !== undefined && !BUSINESS_STATUSES.has(error.status)) return undefined
  const text = error.serverMessage.replace(FIELD_PREFIX, '').trim()
  return text === '' ? undefined : text
}

/** What to tell someone whose request was refused: the backend's words for a business rule, otherwise why it failed. */
export const refusalText = (error: unknown): string => businessMessage(error) ?? failureText(error)
