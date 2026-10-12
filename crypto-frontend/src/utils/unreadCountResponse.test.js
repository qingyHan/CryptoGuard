import { describe, expect, it } from 'vitest'
import { parseUnreadCount } from './unreadCountResponse'

describe('unread count contract', () => {
  it.each([
    0,
    12,
    { code: 200, data: 0 },
    { code: 200, data: 12 },
    { count: 12 },
    { data: '12' },
    ' 12 '
  ])('normalizes a valid count: %j', (response) => {
    const result = parseUnreadCount(response)
    expect(typeof result).toBe('number')
    expect(Number.isSafeInteger(result)).toBe(true)
    expect(result).toBe(
      response === 0 || (typeof response === 'object' && response.data === 0) ? 0 : 12
    )
  })
  it.each([
    null,
    undefined,
    false,
    true,
    '',
    ' ',
    [],
    [1],
    {},
    -1,
    1.2,
    NaN,
    Infinity,
    Number.MAX_SAFE_INTEGER + 1,
    { data: null },
    { count: false },
    { data: '' },
    { data: [] },
    { data: 1.2 },
    { data: null, count: 3 }
  ])('rejects invalid or missing count: %j', (response) => {
    expect(() => parseUnreadCount(response)).toThrow('未读预警数量响应格式无效')
  })
  it.each([204, 401, 403])(
    'rejects controlled business status %s even with numeric data',
    (code) => {
      expect(() => parseUnreadCount({ code, data: 7 })).toThrow('未读预警数量请求未成功')
    }
  )
})
