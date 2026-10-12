import { beforeEach, describe, expect, it, vi } from 'vitest'

const installLocalStorage = () => {
  const values = new Map()
  Object.defineProperty(globalThis, 'localStorage', {
    configurable: true,
    value: {
      getItem: vi.fn((key) => values.get(key) ?? null),
      setItem: vi.fn((key, value) => values.set(key, String(value))),
      removeItem: vi.fn((key) => values.delete(key))
    }
  })
}

describe('request refresh cooldown', () => {
  it('does not clear a newer login when an older refresh fails', async () => {
    const instance = vi.fn()
    instance.interceptors = { request: { use: vi.fn() }, response: { use: vi.fn() } }
    vi.doMock('axios', () => ({ default: { create: () => instance, isCancel: () => false } }))
    vi.doMock('element-plus', () => ({ ElMessage: { error: vi.fn() } }))
    let fail
    const refreshToken = vi.fn(
      () =>
        new Promise((_, reject) => {
          fail = reject
        })
    )
    vi.doMock('@/api/auth', () => ({ refreshToken }))
    const { setAuthTokens, getAccessToken } = await import('./request')
    setAuthTokens('old')
    const onError = instance.interceptors.response.use.mock.calls[0][1]
    const error = { response: { status: 401 }, config: { url: '/test' } }
    const pending = onError(error)
    const result = expect(pending).rejects.toBe(error)
    await vi.waitFor(() => expect(refreshToken).toHaveBeenCalledOnce())
    setAuthTokens('new')
    fail(new Error('stale refresh'))
    await result
    expect(getAccessToken()).toBe('new')
  })
  beforeEach(() => {
    vi.resetModules()
    installLocalStorage()
  })

  it('连续网络失败只触发一次 refresh 调用', async () => {
    const requestInstance = vi.fn()
    requestInstance.interceptors = {
      request: { use: vi.fn() },
      response: { use: vi.fn() }
    }
    vi.doMock('axios', () => ({
      default: {
        create: vi.fn(() => requestInstance),
        isCancel: vi.fn(() => false)
      }
    }))
    vi.doMock('element-plus', () => ({
      ElMessage: { error: vi.fn(), warning: vi.fn() }
    }))
    const refreshToken = vi.fn().mockRejectedValue(new Error('gateway unavailable'))
    vi.doMock('@/api/auth', () => ({ refreshToken }))
    const { ensureAccessToken } = await import('./request')

    const first = await ensureAccessToken()
    const second = await ensureAccessToken()

    expect(first).toBe(false)
    expect(second).toBe(false)
    expect(refreshToken).toHaveBeenCalledTimes(1)
  })
})
