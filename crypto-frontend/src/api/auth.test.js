import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const { request, clearAuthTokens, setAuthTokens } = vi.hoisted(() => ({
  request: vi.fn(),
  clearAuthTokens: vi.fn(),
  setAuthTokens: vi.fn()
}))

vi.mock('@/utils/request', () => ({
  default: request,
  clearAuthTokens,
  getRefreshToken: vi.fn(),
  setAuthTokens
}))

import {
  getUserProfile,
  observeBrowserSession,
  login,
  refreshToken,
  fetchMe,
  isDevelopmentDemoSession,
  logout,
  registerAccount,
  restoreDevelopmentDemoSession,
  startDevelopmentDemoSession
} from './auth'
import { parseAuthenticationResponse, parseUserProfileResponse } from '@/contracts/auth'

describe('auth API', () => {
  it.each([refreshToken, fetchMe])(
    'does not restore an obsolete identity after logout (%#)',
    async (read) => {
      let complete
      request.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            complete = resolve
          })
      )
      const pending = read()
      request.mockResolvedValueOnce({ code: 200, data: null })
      await logout()
      setAuthTokens.mockClear()
      complete({
        code: 200,
        data: {
          accessToken: 'old',
          user: { userId: 1, username: 'old' },
          userId: 1,
          username: 'old'
        }
      })
      await expect(pending).rejects.toThrow()
      expect(setAuthTokens).not.toHaveBeenCalled()
      expect(getUserProfile()).toBeNull()
    }
  )

  it('does not let a late logout clear a newer login', async () => {
    let finishLogout
    request.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishLogout = resolve
        })
    )
    const pending = logout()
    request.mockResolvedValueOnce({
      code: 200,
      data: { accessToken: 'new', user: { userId: 2, username: 'new' } }
    })
    await login('new', 'test')
    clearAuthTokens.mockClear()
    finishLogout({ code: 200 })
    await pending
    expect(clearAuthTokens).not.toHaveBeenCalled()
    expect(getUserProfile()).toMatchObject({ userId: 2 })
  })
  beforeEach(() => {
    request.mockReset()
    clearAuthTokens.mockReset()
    setAuthTokens.mockReset()
    localStorage.clear()
  })

  it('rejects malformed authentication and profile envelopes at the contract boundary', () => {
    expect(() => parseAuthenticationResponse({ code: 200, data: { accessToken: '' } })).toThrow(
      '认证响应格式无效'
    )
    expect(() => parseUserProfileResponse({ code: 200, data: { username: 'x' } })).toThrow(
      '用户信息响应格式无效'
    )
  })

  it('unwraps a registered user profile from ApiResponse', async () => {
    request.mockResolvedValue({
      code: 200,
      data: { userId: 9, username: 'new-user' }
    })

    await expect(
      registerAccount({
        username: 'new-user',
        password: 'secret',
        email: 'new@example.com',
        displayName: 'new-user'
      })
    ).resolves.toEqual({ userId: 9, username: 'new-user' })
    expect(request).toHaveBeenCalledWith(
      expect.objectContaining({
        url: '/auth/register',
        method: 'post',
        data: expect.objectContaining({ username: 'new-user' })
      })
    )
  })

  it('creates and restores a development-only demo session without calling the backend', () => {
    const session = startDevelopmentDemoSession()

    expect(session).toMatchObject({
      accessToken: 'development-demo-access-token',
      demo: true,
      user: { username: 'local-demo', roles: ['ROLE_ADMIN', 'ROLE_OPS'] }
    })
    expect(setAuthTokens).toHaveBeenCalledWith('development-demo-access-token', null)
    expect(getUserProfile()).toMatchObject({ displayName: '本地演示' })
    expect(isDevelopmentDemoSession()).toBe(true)

    setAuthTokens.mockClear()
    expect(restoreDevelopmentDemoSession()).toBe(true)
    expect(setAuthTokens).toHaveBeenCalledWith('development-demo-access-token', null)
    expect(request).not.toHaveBeenCalled()
  })

  it('logs out of a demo session locally and clears its persisted marker', async () => {
    startDevelopmentDemoSession()
    request.mockClear()

    await logout()

    expect(request).not.toHaveBeenCalled()
    expect(clearAuthTokens).toHaveBeenCalledOnce()
    expect(getUserProfile()).toBeNull()
    expect(isDevelopmentDemoSession()).toBe(false)
  })
})

describe('cross-tab authentication boundary', () => {
  let stop
  const notify = (key, oldValue = null, newValue = null, storageArea = localStorage) => {
    window.dispatchEvent(new StorageEvent('storage', { key, oldValue, newValue, storageArea }))
  }
  beforeEach(() => {
    request.mockReset()
    clearAuthTokens.mockReset()
    setAuthTokens.mockReset()
    localStorage.clear()
  })
  afterEach(() => stop?.())

  it.each(['crypto_guard_session_change', 'user_profile'])(
    'invalidates a restored page when %s changed without a storage event',
    (key) => {
      localStorage.setItem('user_profile', '{"userId":1}')
      const invalidated = vi.fn()
      stop = observeBrowserSession(invalidated)
      window.dispatchEvent(new Event('pagehide'))
      localStorage.setItem(key, key === 'user_profile' ? '{"userId":2}' : 'new-session')
      window.dispatchEvent(new Event('pagehide'))
      window.dispatchEvent(new Event('pageshow'))
      window.dispatchEvent(new Event('pageshow'))
      expect(invalidated).toHaveBeenCalledExactlyOnceWith('session-changed')
      expect(clearAuthTokens).toHaveBeenCalledOnce()
      expect(request).not.toHaveBeenCalled()
    }
  )

  it('keeps an unchanged restored session and removes restoration listeners on disposal', () => {
    const invalidated = vi.fn()
    stop = observeBrowserSession(invalidated)
    window.dispatchEvent(new Event('pagehide'))
    window.dispatchEvent(new Event('pageshow'))
    expect(invalidated).not.toHaveBeenCalled()
    window.dispatchEvent(new Event('pagehide'))
    stop()
    localStorage.setItem('crypto_guard_session_change', 'new-session')
    window.dispatchEvent(new Event('pageshow'))
    expect(invalidated).not.toHaveBeenCalled()
  })

  it.each([
    ['crypto_guard_session_change', 'old', 'new'],
    ['user_profile', '{"userId":1}', '{"userId":2}'],
    ['user_profile', '{"userId":1}', null],
    ['user_profile', '{"userId":1}', 'invalid'],
    [null, null, null]
  ])('invalidates once for %s without deleting the new account or its drafts', (key, old, next) => {
    localStorage.setItem('user_profile', '{"userId":2}')
    localStorage.setItem('copilot:chat:draft:user:2', '新用户草稿')
    const invalidated = vi.fn()
    stop = observeBrowserSession(invalidated)
    notify(key, old, next)
    notify('crypto_guard_session_change', 'old', 'new')
    expect(invalidated).toHaveBeenCalledOnce()
    expect(clearAuthTokens).toHaveBeenCalledOnce()
    expect(request).not.toHaveBeenCalled()
    expect(getUserProfile()).toEqual({ userId: 2 })
    expect(localStorage.getItem('copilot:chat:draft:user:2')).toBe('新用户草稿')
  })

  it('ignores profile refresh, preferences and sessionStorage, and removes its listener', () => {
    const invalidated = vi.fn()
    stop = observeBrowserSession(invalidated)
    notify('user_profile', '{"userId":1}', '{"userId":1,"displayName":"updated"}')
    notify('theme', 'light', 'dark')
    notify('crypto_guard_session_change', 'a', 'b', sessionStorage)
    expect(invalidated).not.toHaveBeenCalled()
    stop()
    notify('crypto_guard_session_change', 'a', 'b')
    expect(invalidated).not.toHaveBeenCalled()
  })

  it('invalidates the originating tab after explicit logout as well', async () => {
    const invalidated = vi.fn()
    stop = observeBrowserSession(invalidated)
    request.mockResolvedValueOnce({ code: 200 })
    await logout()
    expect(invalidated).toHaveBeenCalledExactlyOnceWith('signed-out')
    expect(getUserProfile()).toBeNull()
    expect(localStorage.getItem('crypto_guard_session_change')).toBeTruthy()
  })

  it.each([login, refreshToken, fetchMe])(
    'rejects late authentication after external invalidation (%#)',
    async (read) => {
      let complete
      request.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            complete = resolve
          })
      )
      stop = observeBrowserSession(vi.fn())
      const pending = read('test', 'test-only')
      notify('crypto_guard_session_change', 'old', 'new')
      complete({
        code: 200,
        data: {
          accessToken: 'obsolete',
          user: { userId: 1 },
          userId: 1,
          username: 'old'
        }
      })
      await expect(pending).rejects.toThrow('认证会话已变更')
      expect(setAuthTokens).not.toHaveBeenCalled()
      expect(getUserProfile()).toBeNull()
    }
  )

  it('broadcasts explicit logins including the same user, but not token renewal', async () => {
    request.mockResolvedValue({
      code: 200,
      data: {
        accessToken: 'test-only',
        user: { userId: 1, username: 'same-user' }
      }
    })
    await login('same-user', 'test-only')
    const first = localStorage.getItem('crypto_guard_session_change')
    expect(first).toBeTruthy()
    expect(first).not.toContain('test-only')
    await refreshToken()
    expect(localStorage.getItem('crypto_guard_session_change')).toBe(first)
    await login('same-user', 'test-only')
    expect(localStorage.getItem('crypto_guard_session_change')).not.toBe(first)
  })

  it('rejects a stale renewal before the browser dispatches its storage event', async () => {
    let complete
    request.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        })
    )
    const pending = refreshToken()
    localStorage.setItem('crypto_guard_session_change', 'external-login')
    complete({ code: 200, data: { accessToken: 'old', user: { userId: 1 } } })
    await expect(pending).rejects.toThrow('认证会话已变更')
    expect(setAuthTokens).not.toHaveBeenCalled()
  })

  it.each([refreshToken, fetchMe])(
    'rejects an old response when the shared profile changes before the revision is published (%#)',
    async (read) => {
      localStorage.setItem('user_profile', '{"userId":1}')
      let complete
      request.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            complete = resolve
          })
      )
      const pending = read()
      localStorage.setItem('user_profile', '{"userId":2}')
      complete({
        code: 200,
        data: { accessToken: 'obsolete', user: { userId: 1 }, userId: 1, username: 'old' }
      })
      await expect(pending).rejects.toThrow('认证会话已变更')
      expect(setAuthTokens).not.toHaveBeenCalled()
      expect(getUserProfile()).toEqual({ userId: 2 })
    }
  )

  it('allows a pending profile response when only same-user display metadata changes', async () => {
    localStorage.setItem('user_profile', '{"userId":1,"displayName":"before"}')
    let complete
    request.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        })
    )
    const pending = fetchMe()
    localStorage.setItem('user_profile', '{"userId":1,"displayName":"updated"}')
    complete({ code: 200, data: { userId: 1, username: 'same', displayName: 'server' } })
    await expect(pending).resolves.toMatchObject({ userId: 1, displayName: 'server' })
  })

  it('does not clear an external login when an earlier logout finishes before its storage event', async () => {
    let complete
    request.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        })
    )
    const pending = logout()
    localStorage.setItem('crypto_guard_session_change', 'external-login')
    localStorage.setItem('user_profile', '{"userId":2}')
    complete({ code: 200 })
    await pending
    expect(clearAuthTokens).not.toHaveBeenCalled()
    expect(getUserProfile()).toEqual({ userId: 2 })
  })
})
