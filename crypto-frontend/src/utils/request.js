import axios from 'axios'
import { ElMessage } from 'element-plus'
import { devError } from './devLog'
import { createRefreshBackoff } from './refreshBackoff'

const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
/** @type {string|null} */
let accessTokenInMemory = null
/** @type {WeakMap<object, string|null>} */
const dispatchedTokens = new WeakMap()

export const getAccessToken = () => accessTokenInMemory
// 刷新令牌由后端通过 HttpOnly Cookie 管理，脚本无法读取其内容。
export const getRefreshToken = () => null

export const ensureAccessToken = async () => {
  if (accessTokenInMemory) {
    return true
  }
  return attemptRefreshOnce()
}

const request = axios.create({
  baseURL,
  timeout: 30000,
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json'
  }
})

// 请求拦截器
request.interceptors.request.use(
  (config) => {
    const token = accessTokenInMemory
    dispatchedTokens.set(config, token)
    if (
      token &&
      !String(config.url || '').includes('/auth/login') &&
      !String(config.url || '').includes('/auth/register')
    ) {
      config.headers['Authorization'] = `Bearer ${token}`
    }
    return config
  },
  (error) => Promise.reject(error)
)

// 页面显式接管反馈时只关闭弹窗；异常仍交给调用方更新可见状态。
let lastRateLimitToast = 0

// 业务"非错误空状态"码白名单：后端约定 204 = no-content；
// 命中后不弹错，由业务层按 res.data 自行处理。
const BUSINESS_EMPTY_CODES = new Set([204])
// 业务错误码不弹 toast 的列表（保留必要静默路径）
const SILENT_BUSINESS_CODES = new Set([401, 403])

// 401 单飞刷新：并发请求只触发一次 refresh，其他请求挂起等待
/** @type {Promise<boolean>|null} */
let refreshInFlight = null
const refreshBackoff = createRefreshBackoff()

async function attemptRefreshOnce() {
  if (refreshInFlight) return refreshInFlight
  if (!refreshBackoff.canAttempt()) return false
  refreshInFlight = (async () => {
    try {
      const mod = await import('@/api/auth')
      await mod.refreshToken({ errorFeedback: 'inline' })
      refreshBackoff.recordSuccess()
      return true
    } catch (err) {
      refreshBackoff.recordFailure()
      return false
    } finally {
      refreshInFlight = null
    }
  })()
  return refreshInFlight
}

request.interceptors.response.use(
  (response) => {
    const res = response.data
    if (res && res.code !== undefined && res.code !== 200) {
      // 空状态/受控业务码不弹错，业务层自行判断
      if (BUSINESS_EMPTY_CODES.has(res.code) || SILENT_BUSINESS_CODES.has(res.code)) {
        return res
      }
      if (response.config.errorFeedback !== 'inline') {
        ElMessage.error(res.message || '业务请求失败')
      }
      return Promise.reject(
        Object.assign(new Error(res.message || '业务请求失败'), { status: res.code })
      )
    }
    return res
  },
  async (error) => {
    // 不在生产直接调用 console；统一走日志入口，便于后续接入上报。
    if (import.meta.env.DEV) {
      devError('[Network Error]', error)
    }
    const status = error.response ? error.response.status : null
    const originalConfig = error.config

    // 旧会话请求不得使用新会话令牌重放，也不能清除新会话。
    if (
      status === 401 &&
      originalConfig &&
      dispatchedTokens.has(originalConfig) &&
      dispatchedTokens.get(originalConfig) !== accessTokenInMemory
    ) {
      return Promise.reject(error)
    }

    if (status === 429) {
      const now = Date.now()
      if (originalConfig?.errorFeedback !== 'inline' && now - lastRateLimitToast > 10000) {
        lastRateLimitToast = now
        ElMessage.warning({
          message: '请求频率过高，部分数据暂缓加载',
          duration: 5000,
          grouping: true
        })
      }
      return Promise.reject(error)
    }

    // 401 单飞刷新 + 重放原请求
    if (status === 401 && originalConfig && !originalConfig.__retried401) {
      originalConfig.__retried401 = true
      // 排除 refresh / login 自身，避免死循环
      const url = originalConfig.url || ''
      if (url.includes('/auth/refresh') || url.includes('/auth/login')) {
        clearAuthTokens()
        return Promise.reject(error)
      }
      const tokenBeforeRefresh = accessTokenInMemory
      const ok = await attemptRefreshOnce()
      if (!ok) {
        // 等待刷新期间可能已经建立新登录会话。
        if (accessTokenInMemory === tokenBeforeRefresh) clearAuthTokens()
        return Promise.reject(error)
      }
      // 刷新后用最新 token 重发原请求
      originalConfig.headers = originalConfig.headers || {}
      const token = accessTokenInMemory
      if (token) {
        originalConfig.headers['Authorization'] = `Bearer ${token}`
      }
      return request(originalConfig)
    }

    // 主动取消 / AbortController 触发的 cancel，不弹错
    if (error.code === 'ERR_CANCELED' || axios.isCancel?.(error)) {
      return Promise.reject(error)
    }

    if (status === 401) {
      // 第二次 401（刷新失败或已重试过），静默；由路由守卫跳登录
      return Promise.reject(error)
    }

    if (originalConfig?.errorFeedback === 'inline') return Promise.reject(error)

    const message = error.response?.data?.message || error.message || '网络连接异常'
    ElMessage.error({
      message: `请求失败(${status || 'ERR'}): ${message}`,
      duration: 5000,
      grouping: true
    })
    return Promise.reject(error)
  }
)

/** @param {string|null|undefined} accessToken @param {string|null|undefined} [refreshToken] */
export const setAuthTokens = (accessToken, refreshToken) => {
  accessTokenInMemory = accessToken || null
  if (accessTokenInMemory) {
    refreshBackoff.recordSuccess()
  }
  // refreshToken 参数仅为旧调用方兼容保留，令牌不再写入浏览器存储。
  void refreshToken
}

export const clearAuthTokens = () => {
  accessTokenInMemory = null
  refreshBackoff.recordSuccess()
  try {
    // 清理旧版本可能遗留的明文令牌；当前刷新 Cookie 由服务端注销接口清除。
    localStorage.removeItem('refresh_token')
    localStorage.removeItem('access_token')
    localStorage.removeItem('token')
  } catch {
    /* noop */
  }
}

export default request
