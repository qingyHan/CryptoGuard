import { describe, expect, it } from 'vitest'

import { ApiError, failureText, viewOf, type ApiErrorKind } from '@/shared/lib/errors'

const failure = (kind: ApiErrorKind): ApiError =>
  new ApiError({ kind, endpoint: 'GET /monitor/overview', message: 'raw', serverMessage: 'Internal: stack trace' })

describe('failureText', () => {
  it.each([
    ['network', '网络不可达'],
    ['timeout', '请求超时'],
    ['server', '服务内部错误'],
    ['forbidden', '无权访问'],
    ['unauthorized', '登录已过期'],
    ['rate-limited', '请求过于频繁'],
    ['contract', '返回的数据无法识别'],
  ] as const)('says a %s failure as %s, never the backend’s own message', (kind, text) => {
    expect(failureText(failure(kind))).toBe(text)
  })

  it('says a failure it cannot classify plainly', () => {
    expect(failureText(new Error('boom'))).toBe('读取失败')
  })

  it.each(['GET /monitor/overview', 'POST /auth/login', 'POST /strategies'])(
    'describes authentication unavailability without promising session or retry state for %s',
    (endpoint) => {
      const down = new ApiError({
        kind: 'server',
        endpoint,
        message: 'Authentication backend unavailable',
        status: 503,
        code: 20_003,
      })
      expect(failureText(down)).toBe('认证服务暂不可用，请稍后重试')
      expect(failureText(new ApiError({ kind: 'server', endpoint: 'GET /x', message: 'x', status: 503 }))).toBe(
        '服务内部错误',
      )
    },
  )
})

describe('viewOf', () => {
  it('drops data the account may not read, keeps an earlier reading through a failed refresh, and tells the two apart [A-R7-26→M69]', () => {
    expect(viewOf({ data: [1], isError: false, error: null })).toEqual({ data: [1], failed: false, denied: false })
    expect(viewOf({ data: [1], isError: true, error: failure('server') })).toEqual({
      data: [1],
      failed: true,
      denied: false,
    })
    for (const kind of ['forbidden', 'unauthorized'] as const) {
      expect(viewOf({ data: [1], isError: true, error: failure(kind) })).toEqual({
        data: undefined,
        failed: true,
        denied: true,
      })
    }
    // Nothing read yet and nothing failed: neither empty nor failed, still loading.
    expect(viewOf({ data: undefined, isError: false, error: null })).toEqual({
      data: undefined,
      failed: false,
      denied: false,
    })
    // An empty answer is data, not a failure.
    expect(viewOf({ data: [], isError: false, error: null })).toEqual({ data: [], failed: false, denied: false })
  })
})
