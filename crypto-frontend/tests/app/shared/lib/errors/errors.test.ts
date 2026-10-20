import { describe, expect, it } from 'vitest'

import { ApiError, failureText, type ApiErrorKind } from '@/shared/lib/errors'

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
})
