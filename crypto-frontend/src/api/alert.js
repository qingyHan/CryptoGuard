import transport from '@/utils/request'

// request.js 返回后端业务信封，不是 AxiosResponse；在此统一拒绝业务失败。
const transportRequest =
  /** @type {<T>(config: import('axios').AxiosRequestConfig) => Promise<import('@/contracts/http').ApiResponse<T>>} */ (
    /** @type {unknown} */ (transport)
  )

/**
 * 所有预警端点共享的响应边界。保留完整业务信封，页面层仍可读取
 * records、通知概览等各自字段；这里只阻止非对象响应绕过契约。
 * @param {import('axios').AxiosRequestConfig} config
 * @template T
 * @returns {Promise<import('@/contracts/http').ApiResponse<any>>}
 */
const request = (config) =>
  transportRequest(config).then((response) => {
    if (!response || typeof response !== 'object' || Array.isArray(response)) {
      throw new Error('预警接口响应格式无效')
    }
    if ('code' in response && response.code !== 200 && response.code !== 204) {
      throw Object.assign(new Error('预警接口请求未成功'), { status: response.code })
    }
    return response
  })

/**
 * 获取预警列表
 */
/** @param {Record<string, unknown>|undefined} params @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').AlertPage>>} */
export const getAlerts = (params, options = {}) => {
  return request({
    ...options,
    url: '/alerts',
    method: 'get',
    params
  })
}

/**
 * 获取预警详情
 */
/** @param {string|number} alertId @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').AlertRecord>>} */
export const getAlertDetail = (alertId) => {
  return request({
    url: `/alerts/${alertId}`,
    method: 'get'
  })
}

/**
 * 标记预警已读
 */
/** @param {string|number} alertId @returns {Promise<import('@/contracts/http').ApiResponse<null>>} */
export const markAlertAsRead = (alertId) => {
  return request({
    url: `/alerts/${alertId}/read`,
    method: 'put'
  })
}

/**
 * 解除预警
 */
/** @param {string|number} alertId @returns {Promise<import('@/contracts/http').ApiResponse<null>>} */
export const resolveAlert = (alertId) => {
  return request({
    url: `/alerts/${alertId}/resolve`,
    method: 'put'
  })
}

/**
 * 批量标记预警已读
 */
/** @param {(string|number)[]} alertIds @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').AlertBatchResult>>} */
export const batchMarkAsRead = (alertIds) => {
  return request({
    url: '/alerts/batch-read',
    method: 'put',
    data: alertIds // 后端期望直接接收 Long[] 数组
  })
}

/**
 * 获取未读预警数量
 */
/** @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<import('@/contracts/http').ApiResponse<number>>} */
export const getUnreadCount = (options = {}) => {
  return request({
    ...options,
    url: '/alerts/unread/count',
    method: 'get'
  })
}

/**
 * 获取预警统计数据
 */
/** @returns {Promise<import('@/contracts/http').ApiResponse<Record<string, unknown>>>} */
export const getAlertStats = () => {
  return request({
    url: '/alerts/statistics',
    method: 'get'
  })
}

/**
 * 删除单个预警
 */
/** @param {string|number} alertId @returns {Promise<import('@/contracts/http').ApiResponse<null>>} */
export const deleteAlert = (alertId) => {
  return request({
    url: `/alerts/${alertId}`,
    method: 'delete'
  })
}

/**
 * 批量删除预警
 */
/** @param {(string|number)[]} alertIds @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').AlertBatchResult>>} */
export const batchDeleteAlerts = (alertIds) => {
  return request({
    url: '/alerts/batch',
    method: 'delete',
    data: alertIds
  })
}

/**
 * 删除过期预警
 */
/** @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').AlertCleanupResult>>} */
export const deleteExpiredAlerts = (days = 30) => {
  return request({
    url: '/alerts/expired',
    method: 'delete',
    params: { days }
  })
}

/**
 * 获取预警通知路由概览
 */
/** @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').NotificationOverview>>} */
export const getAlertNotificationOverview = (limit = 20) => {
  return request({
    url: '/alerts/notifications/overview',
    method: 'get',
    params: { limit }
  })
}

/**
 * 标记通知送达记录为已读
 */
/** @param {string|number} id @returns {Promise<import('@/contracts/http').ApiResponse<null>>} */
export const markAlertNotificationRead = (id) => {
  return request({
    url: `/alerts/notifications/${id}/read`,
    method: 'put'
  })
}

/**
 * 重试失败的外部预警通知
 */
/** @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').NotificationRetryResult>>} */
export const retryFailedAlertNotifications = (limit = 20) => {
  return request({
    url: '/alerts/notifications/retry-failed',
    method: 'post',
    params: { limit }
  })
}

/**
 * 获取预警通知路由规则
 */
/** @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').NotificationRule[]>>} */
export const listAlertNotificationRules = () => {
  return request({
    url: '/alerts/notifications/rules',
    method: 'get'
  })
}

/**
 * 保存预警通知路由规则
 */
/** @returns {Promise<import('@/contracts/http').ApiResponse<import('@/contracts/alert').NotificationRule>>} */
export const saveAlertNotificationRule = (payload = {}) => {
  return request({
    url: '/alerts/notifications/rules',
    method: 'post',
    data: payload
  })
}

/**
 * 删除预警通知路由规则
 */
/** @param {string|number} id @returns {Promise<import('@/contracts/http').ApiResponse<null>>} */
export const deleteAlertNotificationRule = (id) => {
  return request({
    url: `/alerts/notifications/rules/${id}`,
    method: 'delete'
  })
}
