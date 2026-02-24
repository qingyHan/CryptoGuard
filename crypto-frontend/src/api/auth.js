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

export const login = async (username, password) => {
  const res = await request({
    url: '/v2/auth/login',
    method: 'post',
    data: { username, password }
  })
  if (res?.accessToken) {
    setAuthTokens(res.accessToken, res.refreshToken)
    setUserProfile(res.user || null)
  }
  return res
}

export const fetchMe = async () => {
  const profile = await request({
    url: '/v2/auth/me',
    method: 'get'
  })
  if (profile) {
    setUserProfile(profile)
  }
  return profile
}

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
