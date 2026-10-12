/**
 * 传输层保留受控业务错误；展示快照或操作成功前必须先验证响应。
 * @param {unknown} response
 * @returns {unknown}
 */
export function unwrapNotificationResponse(response) {
  if (!response || typeof response !== 'object' || Array.isArray(response)) {
    throw new Error('通知响应格式无效')
  }
  if ('code' in response && response.code !== 200) {
    throw Object.assign(new Error('通知请求未成功'), { status: response.code })
  }
  return 'data' in response ? response.data : response
}

export { isPermissionError as isNotificationPermissionError } from './dataState'
