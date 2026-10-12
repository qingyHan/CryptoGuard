import request, { setAuthTokens, clearAuthTokens } from '@/utils/request'
import { parseAuthenticationResponse, parseUserProfileResponse } from '@/contracts/auth'

const USER_PROFILE_KEY = 'user_profile'
const SESSION_CHANGE_KEY = 'crypto_guard_session_change'
const SIGNED_OUT_EVENT = 'crypto-guard-signed-out'
let sessionGeneration = 0
// 同时核对身份，覆盖新资料已写入、共享代次和 storage 事件尚未发布的时间窗。
const sessionRevision = () =>
  JSON.stringify([
    sessionGeneration,
    localStorage.getItem(SESSION_CHANGE_KEY),
    profileIdentity(localStorage.getItem(USER_PROFILE_KEY))
  ])
/** @param {string} generation */
const assertCurrentSession = (generation) => {
  if (generation !== sessionRevision()) throw new Error('认证会话已变更，请重试')
}
const DEVELOPMENT_DEMO_SESSION_KEY = 'crypto_guard_development_demo_session'
const DEVELOPMENT_DEMO_ACCESS_TOKEN = 'development-demo-access-token'
const DEVELOPMENT_DEMO_PROFILE = Object.freeze({
  userId: -1,
  username: 'local-demo',
  displayName: '本地演示',
  roles: ['ROLE_ADMIN', 'ROLE_OPS']
})

// 只广播无敏感信息的会话代次；续签不广播，避免各标签页相互踢出。
const publishSessionChange = () => {
  localStorage.setItem(SESSION_CHANGE_KEY, crypto.randomUUID())
}

/** @param {string|null} raw */
const profileIdentity = (raw) => {
  try {
    return raw ? (JSON.parse(raw)?.userId ?? null) : null
  } catch {
    return null
  }
}

/** 跨标签身份变化只使本页失效，不删除新账号资料或调用服务端登出。
 * @param {(reason: 'session-changed'|'signed-out') => void} onInvalidated
 */
export const observeBrowserSession = (onInvalidated) => {
  let invalidated = false
  /** @type {string|null} */
  let suspendedRevision = null
  /** @param {'session-changed'|'signed-out'} reason */
  const invalidate = (reason) => {
    if (invalidated) return
    invalidated = true
    sessionGeneration++
    clearAuthTokens()
    onInvalidated(reason)
  }
  /** @param {StorageEvent} event */
  const onStorage = (event) => {
    if (invalidated || event.storageArea !== localStorage) return
    const identityChanged =
      event.key === USER_PROFILE_KEY &&
      profileIdentity(event.oldValue) !== profileIdentity(event.newValue)
    if (event.key !== null && event.key !== SESSION_CHANGE_KEY && !identityChanged) return
    invalidate('session-changed')
  }
  const onSignedOut = () => invalidate('signed-out')
  // 冻结页面可能延迟 storage 事件；恢复时先核对共享身份，再允许旧视图继续使用。
  const onSuspend = () => {
    if (!invalidated && suspendedRevision === null) suspendedRevision = sessionRevision()
  }
  const onResume = () => {
    if (suspendedRevision !== null && suspendedRevision !== sessionRevision()) {
      invalidate('session-changed')
    }
    suspendedRevision = null
  }
  const onVisibilityChange = () => {
    if (document.visibilityState === 'hidden') onSuspend()
    else onResume()
  }
  window.addEventListener('storage', onStorage)
  window.addEventListener(SIGNED_OUT_EVENT, onSignedOut)
  window.addEventListener('pagehide', onSuspend)
  window.addEventListener('pageshow', onResume)
  document.addEventListener('visibilitychange', onVisibilityChange)
  return () => {
    window.removeEventListener('storage', onStorage)
    window.removeEventListener(SIGNED_OUT_EVENT, onSignedOut)
    window.removeEventListener('pagehide', onSuspend)
    window.removeEventListener('pageshow', onResume)
    document.removeEventListener('visibilitychange', onVisibilityChange)
  }
}

const clearDevelopmentDemoMarker = () => {
  if (!import.meta.env.DEV) return
  localStorage.removeItem(DEVELOPMENT_DEMO_SESSION_KEY)
}

/** @param {import('@/contracts/auth').UserProfile|null|undefined} profile */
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
  sessionGeneration++
  setAuthTokens(DEVELOPMENT_DEMO_ACCESS_TOKEN, null)
  setUserProfile(DEVELOPMENT_DEMO_PROFILE)
  localStorage.setItem(DEVELOPMENT_DEMO_SESSION_KEY, 'active')
  publishSessionChange()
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
/** @param {string} username @param {string} password @returns {Promise<unknown>} */
export const login = async (username, password) => {
  sessionGeneration++
  const generation = sessionRevision()
  const res = await request({
    url: '/auth/login',
    method: 'post',
    data: { username, password }
  })

  // 后端返回的是 ApiResponse 结构，其数据在 data 字段中
  assertCurrentSession(generation)
  const authData = parseAuthenticationResponse(res)

  if (authData?.accessToken) {
    clearDevelopmentDemoMarker()
    setAuthTokens(authData.accessToken)
    setUserProfile(authData.user || null)
    publishSessionChange()
    return authData
  }

  return res
}

/**
 * 注册账户。
 */
/** @param {import('@/contracts/auth').RegisterAccountInput} input @returns {Promise<unknown>} */
export const registerAccount = async ({ username, password, email, displayName }) => {
  const response = await request({
    url: '/auth/register',
    method: 'post',
    data: { username, password, email, displayName }
  })
  return parseUserProfileResponse(response)
}

/**
 * 获取个人信息
 */
/** @returns {Promise<import('@/contracts/auth').UserProfile|null>} */
export const fetchMe = async () => {
  const generation = sessionRevision()
  const res = await request({
    url: '/auth/me',
    method: 'get'
  })

  assertCurrentSession(generation)
  const profile = parseUserProfileResponse(res)
  if (profile && profile.userId) {
    setUserProfile(profile)
  }
  return profile
}

/**
 * 登出
 */
export const logout = async () => {
  sessionGeneration++
  const generation = sessionRevision()
  if (isDevelopmentDemoSession()) {
    clearDevelopmentDemoMarker()
    clearAuthTokens()
    setUserProfile(null)
    publishSessionChange()
    window.dispatchEvent(new Event(SIGNED_OUT_EVENT))
    return
  }
  try {
    await request({
      url: '/auth/logout',
      method: 'post'
    })
  } finally {
    if (generation === sessionRevision()) {
      clearAuthTokens()
      setUserProfile(null)
      publishSessionChange()
      window.dispatchEvent(new Event(SIGNED_OUT_EVENT))
    }
  }
}

/**
 * 刷新令牌
 */
/** @param {import('@/contracts/http').RequestFeedbackOptions} [options] @returns {Promise<unknown>} */
export const refreshToken = async (options = {}) => {
  const generation = sessionRevision()
  const res = await request({
    ...options,
    url: '/auth/refresh',
    method: 'post'
  })

  assertCurrentSession(generation)
  const authData = parseAuthenticationResponse(res)
  if (authData?.accessToken) {
    setAuthTokens(authData.accessToken)
    setUserProfile(authData.user || null)
    return authData
  }

  return res
}
