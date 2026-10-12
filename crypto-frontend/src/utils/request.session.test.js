import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import request, { setAuthTokens, getAccessToken, clearAuthTokens } from './request'

const refresh = vi.hoisted(() => vi.fn())
vi.mock('@/api/auth', () => ({ refreshToken: refresh }))
vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() } }))
vi.mock('./devLog', () => ({ devError: vi.fn() }))
const originalAdapter = request.defaults.adapter
beforeEach(() => {
  clearAuthTokens()
  refresh.mockReset()
  vi.clearAllMocks()
})
afterEach(() => {
  request.defaults.adapter = originalAdapter
  clearAuthTokens()
})
function unauthorized(config) {
  return new AxiosError('Unauthorized', 'ERR_BAD_REQUEST', config, undefined, {
    config,
    status: 401,
    statusText: 'Unauthorized',
    headers: {},
    data: {}
  })
}
describe('stale HTTP 401 session isolation', () => {
  it.each(['/auth/login', '/auth/refresh', '/protected-write'])(
    'does not clear or replay a late %s failure in the new session',
    async (url) => {
      setAuthTokens('old')
      let rejectRequest
      const adapter = vi
        .fn((config) => Promise.reject(unauthorized(config)))
        .mockImplementationOnce(
          (config) =>
            new Promise((_, reject) => {
              rejectRequest = () => reject(unauthorized(config))
            })
        )
      request.defaults.adapter = adapter
      const pending = request({ url, method: 'post', data: { action: 'old-session' } })
      const result = expect(pending).rejects.toMatchObject({ response: { status: 401 } })
      await vi.waitFor(() => expect(adapter).toHaveBeenCalledOnce())
      setAuthTokens('new')
      rejectRequest()
      await result
      expect(getAccessToken()).toBe('new')
      expect(refresh).not.toHaveBeenCalled()
      expect(adapter).toHaveBeenCalledTimes(1)
    }
  )
  it('still refreshes and retries a request whose session has not changed', async () => {
    setAuthTokens('expired')
    refresh.mockImplementationOnce(async () => {
      setAuthTokens('renewed')
    })
    const adapter = vi
      .fn()
      .mockImplementationOnce((config) => Promise.reject(unauthorized(config)))
      .mockImplementationOnce(async (config) => ({
        config,
        status: 200,
        statusText: 'OK',
        headers: {},
        data: { code: 200, data: 'ok' }
      }))
    request.defaults.adapter = adapter
    await expect(request({ url: '/protected-read' })).resolves.toMatchObject({ data: 'ok' })
    expect(refresh).toHaveBeenCalledOnce()
    expect(adapter).toHaveBeenCalledTimes(2)
    expect(adapter.mock.calls[1][0].headers.Authorization).toBe('Bearer renewed')
  })
})

describe('request feedback ownership', () => {
  it.each([undefined, 'toast', 'inline'])(
    'keeps business failures rejected with %s feedback',
    async (errorFeedback) => {
      request.defaults.adapter = async (config) => ({
        config,
        status: 200,
        statusText: 'OK',
        headers: {},
        data: { code: 503, message: '暂不可用', data: null }
      })
      await expect(request({ url: '/monitor/dq', errorFeedback })).rejects.toMatchObject({
        status: 503
      })
      expect(ElMessage.error).toHaveBeenCalledTimes(errorFeedback === 'inline' ? 0 : 1)
    }
  )

  it.each([403, 429, 503, null])(
    'preserves HTTP %s failures without background toasts',
    async (status) => {
      let failure
      request.defaults.adapter = async (config) => {
        failure = new AxiosError(
          'unavailable',
          'ERR_NETWORK',
          config,
          undefined,
          status === null
            ? undefined
            : { config, status, statusText: 'Error', headers: {}, data: {} }
        )
        throw failure
      }
      const pending = request({ url: '/monitor/dq', errorFeedback: 'inline' })
      await expect(pending).rejects.toBeInstanceOf(AxiosError)
      await expect(pending).rejects.toBe(failure)
      expect(ElMessage.error).not.toHaveBeenCalled()
      expect(ElMessage.warning).not.toHaveBeenCalled()
    }
  )

  it('does not consume foreground rate-limit feedback when a background request fails', async () => {
    request.defaults.adapter = async (config) => {
      throw new AxiosError('rate limit', 'ERR_BAD_REQUEST', config, undefined, {
        config,
        status: 429,
        statusText: 'Error',
        headers: {},
        data: {}
      })
    }
    await expect(request({ url: '/background', errorFeedback: 'inline' })).rejects.toBeInstanceOf(
      AxiosError
    )
    expect(ElMessage.warning).not.toHaveBeenCalled()
    await expect(request({ url: '/foreground' })).rejects.toBeInstanceOf(AxiosError)
    expect(ElMessage.warning).toHaveBeenCalledOnce()
  })

  it('keeps inline ownership through token refresh and replay', async () => {
    setAuthTokens('expired')
    refresh.mockImplementationOnce(async () => setAuthTokens('renewed'))
    const adapter = vi
      .fn()
      .mockImplementationOnce((config) => Promise.reject(unauthorized(config)))
      .mockImplementationOnce(async (config) => {
        throw new AxiosError('offline', 'ERR_NETWORK', config)
      })
    request.defaults.adapter = adapter
    await expect(request({ url: '/monitor/dq', errorFeedback: 'inline' })).rejects.toBeInstanceOf(
      AxiosError
    )
    expect(refresh).toHaveBeenCalledWith({ errorFeedback: 'inline' })
    expect(adapter).toHaveBeenCalledTimes(2)
    expect(adapter.mock.calls[1][0].errorFeedback).toBe('inline')
    expect(ElMessage.error).not.toHaveBeenCalled()
  })
})
