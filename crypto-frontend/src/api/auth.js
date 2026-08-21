import request, { setAuthTokens, clearAuthTokens, getRefreshToken } from '@/utils/request'

const USER_PROFILE_KEY = 'user_profile'
const DEVELOPMENT_DEMO_SESSION_KEY = 'crypto_guard_development_demo_session'
const DEVELOPMENT_DEMO_ACCESS_TOKEN = 'development-demo-access-token'
const DEVELOPMENT_DEMO_PROFILE = Object.freeze({
  userId: -1,
  username: 'local-demo',
  displayName: '本地演示',
  roles: ['ROLE_ADMIN', 'ROLE_OPS']
})

const clearDevelopmentDemoMarker = () => {
  if (!import.meta.env.DEV) return
  localStorage.removeItem(DEVELOPMENT_DEMO_SESSION_KEY)
}

const setUserProfile = (profile) => {
  if (!profile) {
    localStorage.removeItem(USER_PROFILE_KEY)
    return
  }
  localStorage.setItem(USER_PROFILE_KEY, JSON.stringify(profile))
}

export const getUserProfile = () => {
  const raw = localStorage.getItem(USER_PROFILE_KEY)
  if (!raw) return null
  try {
    return JSON.parse(raw)
  } catch (error) {
    return null
  }
}

/**
 * 创建仅供 Vite 本地开发服务器使用的演示会话。
 * 生产构建中的 import.meta.env.DEV 恒为 false，不能借此绕过真实认证。
 */
export const startDevelopmentDemoSession = () => {
  if (!import.meta.env.DEV) {
    throw new Error('本地演示会话仅在开发环境可用')
  }
  setAuthTokens(DEVELOPMENT_DEMO_ACCESS_TOKEN, null)
  setUserProfile(DEVELOPMENT_DEMO_PROFILE)
  localStorage.setItem(DEVELOPMENT_DEMO_SESSION_KEY, 'active')
  return {
    accessToken: DEVELOPMENT_DEMO_ACCESS_TOKEN,
    user: DEVELOPMENT_DEMO_PROFILE,
    demo: true
  }
}

export const isDevelopmentDemoSession = () =>
  import.meta.env.DEV && localStorage.getItem(DEVELOPMENT_DEMO_SESSION_KEY) === 'active'

/** 在页面刷新后恢复内存 token；只恢复开发演示标记，不持久化真实 access token。 */
export const restoreDevelopmentDemoSession = () => {
  if (!isDevelopmentDemoSession()) return false
  setAuthTokens(DEVELOPMENT_DEMO_ACCESS_TOKEN, null)
  if (!getUserProfile()) {
    setUserProfile(DEVELOPMENT_DEMO_PROFILE)
  }
  return true
}

/**
 * 登录
 */
export const login = async (username, password) => {
  const res = await request({
    url: '/auth/login',
    method: 'post',
    data: { username, password }
  })

  // 后端返回的是 ApiResponse 结构，其数据在 data 字段中
  const authData = res?.data || res

  if (authData?.accessToken) {
    clearDevelopmentDemoMarker()
    setAuthTokens(authData.accessToken, authData.refreshToken)
    setUserProfile(authData.user || null)
    return authData
  }

  return res
}

/**
 * 注册账户。
 */
export const registerAccount = async ({ username, password, email, displayName }) => {
  const response = await request({
    url: '/auth/register',
    method: 'post',
    data: { username, password, email, displayName }
  })
  return response?.data ?? response
}

/**
 * 获取个人信息
 */
export const fetchMe = async () => {
  const res = await request({
    url: '/auth/me',
    method: 'get'
  })

  const profile = res?.data || res
  if (profile && profile.userId) {
    setUserProfile(profile)
  }
  return profile
}

/**
 * 登出
 */
export const logout = async () => {
  if (isDevelopmentDemoSession()) {
    clearDevelopmentDemoMarker()
    clearAuthTokens()
    setUserProfile(null)
    return
  }
  const refreshToken = getRefreshToken()
  try {
    await request({
      url: '/auth/logout',
      method: 'post',
      data: { refreshToken }
    })
  } finally {
    clearAuthTokens()
    setUserProfile(null)
  }
}

/**
 * 刷新令牌
 */
export const refreshToken = async () => {
  const currentRefreshToken = getRefreshToken()
  if (!currentRefreshToken) {
    throw new Error('No refresh token available')
  }

  const res = await request({
    url: '/auth/refresh',
    method: 'post',
    data: { refreshToken: currentRefreshToken }
  })

  const authData = res?.data || res
  if (authData?.accessToken) {
    setAuthTokens(authData.accessToken, authData.refreshToken)
    setUserProfile(authData.user || null)
    return authData
  }

  return res
}
