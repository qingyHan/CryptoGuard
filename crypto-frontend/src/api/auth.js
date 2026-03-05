import request, { setAuthTokens, clearAuthTokens } from '@/utils/request'

const USER_PROFILE_KEY = 'user_profile'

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
 * 登录
 */
export const login = async (username, password) => {
  const res = await request({
    url: '/v2/auth/login',
    method: 'post',
    data: { username, password }
  })
  
  // 后端返回的是 ApiResponse 结构，其数据在 data 字段中
  const authData = res?.data || res
  
  if (authData?.accessToken) {
    setAuthTokens(authData.accessToken, authData.refreshToken)
    setUserProfile(authData.user || null)
    return authData
  }
  
  return res
}

/**
 * 获取个人信息
 */
export const fetchMe = async () => {
  const res = await request({
    url: '/v2/auth/me',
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
  const refreshToken = localStorage.getItem('refresh_token')
  try {
    await request({
      url: '/v2/auth/logout',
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
  const currentRefreshToken = localStorage.getItem('refresh_token')
  if (!currentRefreshToken) {
    throw new Error('No refresh token available')
  }
  
  const res = await request({
    url: '/v2/auth/refresh',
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
