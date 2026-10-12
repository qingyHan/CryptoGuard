import { beforeEach, describe, expect, it, vi } from 'vitest'

const authApi = vi.hoisted(() => ({
  getUserProfile: vi.fn(),
  fetchMe: vi.fn(),
  restoreDevelopmentDemoSession: vi.fn()
}))
const requestAuth = vi.hoisted(() => ({
  ensureAccessToken: vi.fn(),
  getAccessToken: vi.fn(),
  getRefreshToken: vi.fn()
}))

vi.mock('@/api/auth', () => authApi)
vi.mock('@/utils/request', () => requestAuth)

import { authenticationGuard, canAccessRouteMeta, routes } from './index'

const childRoute = (path) =>
  routes.flatMap((route) => route.children || []).find((route) => route.path === path)

const navigate = async (to) => {
  const next = vi.fn()
  await authenticationGuard(to, {}, next)
  return next
}

describe('router role metadata', () => {
  it('assigns every main workspace to a task group without moving its URL', () => {
    const mainRoutes = routes
      .find((route) => route.name === 'Layout')
      .children.filter((route) => route.meta.navigation !== 'footer')
    expect(mainRoutes).toHaveLength(13)
    expect([...new Set(mainRoutes.map((route) => route.meta.navigationGroup))]).toEqual([
      '观察',
      '调查',
      '验证',
      '数据与运行'
    ])
    expect(
      mainRoutes.filter((route) => route.meta.navigationGroup === '观察').map((route) => route.path)
    ).toEqual(['dashboard', 'market', 'arbitrage'])
    expect(childRoute('settings').meta.navigation).toBe('footer')
  })

  it('allows admin-only routes only for administrators', () => {
    const route = childRoute('symbol-management')

    expect(route.meta.roles).toEqual(['ROLE_ADMIN'])
    expect(canAccessRouteMeta(route.meta, ['ROLE_ADMIN'])).toBe(true)
    expect(canAccessRouteMeta(route.meta, ['ROLE_OPS'])).toBe(false)
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(false)
  })

  it('allows storage governance for admin and ops roles', () => {
    const route = childRoute('storage-governance')

    expect(route.meta.roles).toEqual(['ROLE_ADMIN', 'ROLE_OPS'])
    expect(canAccessRouteMeta(route.meta, ['ROLE_ADMIN'])).toBe(true)
    expect(canAccessRouteMeta(route.meta, ['ROLE_OPS'])).toBe(true)
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(false)
  })

  it('allows ordinary users to access routes without role metadata', () => {
    const route = childRoute('data-lineage')

    expect(route.meta.roles).toBeUndefined()
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(true)
  })

  it('exposes Copilot as a first-class authenticated workspace', () => {
    const route = childRoute('copilot')

    expect(route.name).toBe('Copilot')
    expect(route.meta).toMatchObject({
      title: '智能研判',
      eyebrow: 'COGNITION',
      module: 'cognition'
    })
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(true)
  })
})

describe('router authentication guard', () => {
  beforeEach(() => {
    authApi.getUserProfile.mockReset().mockReturnValue(null)
    authApi.fetchMe.mockReset().mockResolvedValue(undefined)
    authApi.restoreDevelopmentDemoSession.mockReset().mockReturnValue(false)
    requestAuth.ensureAccessToken.mockReset()
    requestAuth.getAccessToken.mockReset().mockReturnValue(null)
    requestAuth.getRefreshToken.mockReset().mockReturnValue('refresh-only-token')
  })

  it('does not silently restore a demo after another tab changes the session', async () => {
    const next = await navigate({
      path: '/login',
      query: { reason: 'session-changed' },
      meta: { public: true }
    })
    expect(authApi.restoreDevelopmentDemoSession).not.toHaveBeenCalled()
    expect(requestAuth.ensureAccessToken).not.toHaveBeenCalled()
    expect(next).toHaveBeenCalledWith()
  })

  it('does not bounce from login when refresh-only renewal is unavailable', async () => {
    requestAuth.ensureAccessToken.mockResolvedValue(false)

    const protectedNext = await navigate({
      path: '/dashboard',
      fullPath: '/dashboard',
      meta: {}
    })
    expect(protectedNext).toHaveBeenCalledOnce()
    expect(protectedNext).toHaveBeenCalledWith({
      path: '/login',
      query: { redirect: '/dashboard' }
    })

    const loginNext = await navigate({
      path: '/login',
      fullPath: '/login?redirect=/dashboard',
      meta: { public: true }
    })
    expect(loginNext).toHaveBeenCalledOnce()
    expect(loginNext).toHaveBeenCalledWith()
    expect(requestAuth.ensureAccessToken).toHaveBeenCalledOnce()
  })

  it('still skips login when a valid access token is present', async () => {
    requestAuth.getAccessToken.mockReturnValue('access-token')

    const next = await navigate({ path: '/login', fullPath: '/login', meta: { public: true } })

    expect(next).toHaveBeenCalledOnce()
    expect(next).toHaveBeenCalledWith('/dashboard')
  })
})
