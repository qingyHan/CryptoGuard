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

/** Why a read failed, in a few words fit for a status line; never the backend's own message. */
export const failureText = (error: unknown): string =>
  error instanceof ApiError ? FAILURE_TEXT[error.kind] : '读取失败'

/**
 * What to tell someone whose request was refused: the backend's own words for a business rule it
 * enforced (an invalid pair, a limit reached), which it writes for people; otherwise why it failed.
 */
export const refusalText = (error: unknown): string =>
  error instanceof ApiError && error.kind === 'business' && error.serverMessage !== undefined
    ? error.serverMessage
    : failureText(error)
