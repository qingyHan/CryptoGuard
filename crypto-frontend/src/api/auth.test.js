import { beforeEach, describe, expect, it, vi } from 'vitest'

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
  isDevelopmentDemoSession,
  logout,
  registerAccount,
  restoreDevelopmentDemoSession,
  startDevelopmentDemoSession
} from './auth'

describe('auth API', () => {
  beforeEach(() => {
    request.mockReset()
    clearAuthTokens.mockReset()
    setAuthTokens.mockReset()
    localStorage.clear()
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
