import axios from 'axios'
import { ElMessage, ElNotification } from 'element-plus'

const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
const ACCESS_TOKEN_KEY = 'access_token'
const REFRESH_TOKEN_KEY = 'refresh_token'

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
    const token = localStorage.getItem(ACCESS_TOKEN_KEY)
    if (token && !config.url.includes('/auth/login') && !config.url.includes('/auth/register')) {
      config.headers['Authorization'] = `Bearer ${token}`
    }
    return config
  },
  (error) => Promise.reject(error)
)

// 响应拦截器 - 最简化版，确保错误不被静默吞噬
let lastRateLimitToast = 0
request.interceptors.response.use(
  (response) => {
    // 直接返回数据，解包 ApiResponse.data 留给业务层处理或在此统一处理
    const res = response.data
    // 如果后端返回的是标准的 ApiResponse
    if (res.code !== undefined && res.code !== 200) {
      ElMessage.error(res.message || '业务请求失败')
      return Promise.reject(new Error(res.message || 'Error'))
    }
    return res
  },
  (error) => {
    console.error('[Network Error]', error)
    const status = error.response ? error.response.status : null

    // 429 限流：节流显示，10秒内只弹一次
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

    // 401 静默处理（由路由守卫或 auth 逻辑处理）
    if (status === 401) {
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
  localStorage.setItem(ACCESS_TOKEN_KEY, accessToken)
  if (refreshToken) {
    localStorage.setItem(REFRESH_TOKEN_KEY, refreshToken)
  }
}

export const clearAuthTokens = () => {
  localStorage.removeItem(ACCESS_TOKEN_KEY)
  localStorage.removeItem(REFRESH_TOKEN_KEY)
}

export default request
