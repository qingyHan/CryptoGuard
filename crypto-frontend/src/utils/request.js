import axios from 'axios'
import { ElMessage } from 'element-plus'
import { devError } from './devLog'
import { createRefreshBackoff } from './refreshBackoff'

const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
// [C-08 修复] accessToken 不再写入 localStorage，改为模块内存变量持有，
// 抗 XSS（任意脚本无法通过 localStorage 直接窃取）；refreshToken 临时保留在
// localStorage 以支持页面刷新后静默续签——后续可由后端改为 httpOnly Cookie。
const REFRESH_TOKEN_KEY = 'refresh_token'

let accessTokenInMemory = null

export const getAccessToken = () => accessTokenInMemory
export const getRefreshToken = () => {
  try {
    return localStorage.getItem(REFRESH_TOKEN_KEY)
  } catch {
    return null
  }
}

export const ensureAccessToken = async () => {
  if (accessTokenInMemory) {
    return true
  }
  if (!getRefreshToken()) {
    return false
  }
  return attemptRefreshOnce()
}

const request = axios.create({
  baseURL,
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json'
  }
})

// 请求拦截器
request.interceptors.request.use(
  (config) => {
    const token = accessTokenInMemory
    if (token && !config.url.includes('/auth/login') && !config.url.includes('/auth/register')) {
      config.headers['Authorization'] = `Bearer ${token}`
    }
    return config
  },
  (error) => Promise.reject(error)
)

// 响应拦截器 - 最简化版，确保错误不被静默吞噬
let lastRateLimitToast = 0

// [H-W2] 业务"非错误空状态"码白名单：后端约定 204 = no-content；
// 命中后不弹错，由业务层按 res.data 自行处理。
const BUSINESS_EMPTY_CODES = new Set([204])
// 业务错误码不弹 toast 的列表（保留必要静默路径）
const SILENT_BUSINESS_CODES = new Set([401, 403])

// [H-W1] 401 单飞刷新：并发请求只触发一次 refresh，其他请求挂起等待
let refreshInFlight = null
const refreshBackoff = createRefreshBackoff()

async function attemptRefreshOnce() {
  if (refreshInFlight) return refreshInFlight
  if (!refreshBackoff.canAttempt()) return false
  refreshInFlight = (async () => {
    try {
      const mod = await import('@/api/auth')
      await mod.refreshToken()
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
      // [H-W2] 空状态/受控业务码不弹错，业务层自行判断
      if (BUSINESS_EMPTY_CODES.has(res.code) || SILENT_BUSINESS_CODES.has(res.code)) {
        return res
      }
      ElMessage.error(res.message || '业务请求失败')
      return Promise.reject(new Error(res.message || 'Error'))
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

    if (status === 429) {
      const now = Date.now()
      if (now - lastRateLimitToast > 10000) {
        lastRateLimitToast = now
        ElMessage.warning({
          message: '请求频率过高，部分数据暂缓加载',
          duration: 5000,
          grouping: true
        })
      }
      return Promise.reject(error)
    }

    // [H-W1] 401 单飞刷新 + 重放原请求
    if (status === 401 && originalConfig && !originalConfig.__retried401) {
      originalConfig.__retried401 = true
      // 排除 refresh / login 自身，避免死循环
      const url = originalConfig.url || ''
      if (url.includes('/auth/refresh') || url.includes('/auth/login')) {
        clearAuthTokens()
        return Promise.reject(error)
      }
      if (!getRefreshToken()) {
        clearAuthTokens()
        return Promise.reject(error)
      }
      const ok = await attemptRefreshOnce()
      if (!ok) {
        clearAuthTokens()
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

    // [H-W3] 主动取消 / AbortController 触发的 cancel，不弹错
    if (error.code === 'ERR_CANCELED' || axios.isCancel?.(error)) {
      return Promise.reject(error)
    }

    if (status === 401) {
      // 第二次 401（刷新失败或已重试过），静默；由路由守卫跳登录
      return Promise.reject(error)
    }

    const message = error.response?.data?.message || error.message || '网络连接异常'
    ElMessage.error({
      message: `请求失败(${status || 'ERR'}): ${message}`,
      duration: 5000,
      grouping: true
    })
    return Promise.reject(error)
  }
)

export const setAuthTokens = (accessToken, refreshToken) => {
  accessTokenInMemory = accessToken || null
  if (accessTokenInMemory) {
    refreshBackoff.recordSuccess()
  }
  if (refreshToken) {
    try {
      localStorage.setItem(REFRESH_TOKEN_KEY, refreshToken)
    } catch {
      /* noop */
    }
  }
}

export const clearAuthTokens = () => {
  accessTokenInMemory = null
  refreshBackoff.recordSuccess()
  try {
    localStorage.removeItem(REFRESH_TOKEN_KEY)
    // 兼容历史：清理旧版残留的 access_token / token 键
    localStorage.removeItem('access_token')
    localStorage.removeItem('token')
  } catch {
    /* noop */
  }
}

export default request
