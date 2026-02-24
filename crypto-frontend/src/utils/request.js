import axios from 'axios'
import { ElMessage, ElNotification } from 'element-plus'

const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
const ACCESS_TOKEN_KEY = 'access_token'
const REFRESH_TOKEN_KEY = 'refresh_token'
const LEGACY_TOKEN_KEY = 'token'

const request = axios.create({
  baseURL,
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json'
  }
})

const getAccessToken = () => localStorage.getItem(ACCESS_TOKEN_KEY) || localStorage.getItem(LEGACY_TOKEN_KEY)
const getRefreshToken = () => localStorage.getItem(REFRESH_TOKEN_KEY)

export const setAuthTokens = (accessToken, refreshToken) => {
  if (accessToken) {
    localStorage.setItem(ACCESS_TOKEN_KEY, accessToken)
    localStorage.setItem(LEGACY_TOKEN_KEY, accessToken)
  }
  if (refreshToken) {
    localStorage.setItem(REFRESH_TOKEN_KEY, refreshToken)
  }
}

export const clearAuthTokens = () => {
  localStorage.removeItem(ACCESS_TOKEN_KEY)
  localStorage.removeItem(REFRESH_TOKEN_KEY)
  localStorage.removeItem(LEGACY_TOKEN_KEY)
}

const redirectToLogin = () => {
  if (window.location.pathname !== '/login') {
    window.location.href = '/login'
  }
}

let lastErrorTime = 0
let lastErrorMsg = ''
const showErrorOnce = (msg, type = 'error') => {
  const now = Date.now()
  if (msg === lastErrorMsg && now - lastErrorTime < 3000) {
    return
  }
  lastErrorTime = now
  lastErrorMsg = msg
  if (type === 'warning') {
    ElMessage.warning(msg)
  } else {
    ElMessage.error(msg)
  }
}

let refreshing = false
let refreshQueue = []

const flushRefreshQueue = (token, err) => {
  refreshQueue.forEach(({ resolve, reject }) => {
    if (err) {
      reject(err)
    } else {
      resolve(token)
    }
  })
  refreshQueue = []
}

request.interceptors.request.use(
  (config) => {
    const token = getAccessToken()
    if (token) {
      config.headers.Authorization = `Bearer ${token}`
    }
    if (!config._retryCount) {
      config._retryCount = 0
    }
    return config
  },
  (error) => Promise.reject(error)
)

request.interceptors.response.use(
  (response) => {
    const responseData = response.data
    if (responseData && typeof responseData === 'object' && 'code' in responseData) {
      const { code, data, message } = responseData
      if (code === 200 || code === 0) {
        return data !== undefined ? data : responseData
      }
      const businessError = new Error(message || `业务请求失败(code=${code})`)
      businessError.response = {
        status: Number(code) || 400,
        data: responseData
      }
      businessError.isBusinessError = true
      return Promise.reject(businessError)
    }
    return responseData
  },
  async (error) => {
    const config = error.config || {}
    const status = error.response?.status
    const reqUrl = config.url || ''

    const isAuthEndpoint = reqUrl.includes('/v2/auth/login') || reqUrl.includes('/v2/auth/refresh')
    if (status === 401 && !isAuthEndpoint) {
      const refreshToken = getRefreshToken()
      if (!refreshToken) {
        clearAuthTokens()
        redirectToLogin()
        return Promise.reject(error)
      }

      if (refreshing) {
        return new Promise((resolve, reject) => {
          refreshQueue.push({
            resolve: (token) => {
              config.headers.Authorization = `Bearer ${token}`
              resolve(request(config))
            },
            reject
          })
        })
      }

      try {
        refreshing = true
        const refreshResponse = await axios.post(`${baseURL}/v2/auth/refresh`, { refreshToken }, {
          timeout: 10000,
          headers: { 'Content-Type': 'application/json' }
        })
        const payload = refreshResponse.data?.data || refreshResponse.data
        if (!payload?.accessToken) {
          throw new Error('Invalid refresh response')
        }
        setAuthTokens(payload.accessToken, payload.refreshToken)
        flushRefreshQueue(payload.accessToken)
        config.headers.Authorization = `Bearer ${payload.accessToken}`
        return request(config)
      } catch (refreshErr) {
        flushRefreshQueue(null, refreshErr)
        clearAuthTokens()
        redirectToLogin()
        return Promise.reject(refreshErr)
      } finally {
        refreshing = false
      }
    }

    if (!config._retryCount) {
      config._retryCount = 0
    }

    const maxRetries = config.retry !== undefined ? config.retry : 2
    const shouldRetry = config._retryCount < maxRetries &&
      (!error.response || status >= 500 || error.code === 'ECONNABORTED' || error.code === 'ECONNREFUSED')

    if (shouldRetry) {
      config._retryCount += 1
      await new Promise(resolve => setTimeout(resolve, 1000 * config._retryCount))
      return request(config)
    }

    if (error.response) {
      const serverMsg = error.response.data?.message || error.response.data?.msg || ''
      if (status === 403) {
        showErrorOnce('没有权限执行此操作')
      } else if (status === 404) {
        console.warn('Resource not found:', reqUrl)
      } else if (status === 429) {
        showErrorOnce('请求过于频繁，请稍后再试', 'warning')
      } else if (status >= 500) {
        showErrorOnce('服务器暂时不可用，请稍后重试')
      } else if (status >= 400 && serverMsg) {
        showErrorOnce(serverMsg, 'warning')
      }
    } else if (error.code === 'ECONNABORTED') {
      showErrorOnce('请求超时，请检查网络连接', 'warning')
    } else if (error.request) {
      ElNotification({
        title: '网络连接失败',
        message: '无法连接到服务器，请确保后端服务已启动',
        type: 'warning',
        duration: 5000
      })
    }

    return Promise.reject(error)
  }
)

export default request
