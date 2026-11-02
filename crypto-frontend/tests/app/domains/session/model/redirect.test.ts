import { describe, expect, it } from 'vitest'

import { loginReasonMessage, safeRedirect } from '@/domains/session/model/redirect'

describe('safeRedirect (behaviour 15)', () => {
  it.each([
    '/alerts',
    '/market/BTC-USDT',
    '/alerts?status=open&page=2',
    '/dashboard#risk',
    '/',
    '/login-help',
    '/logins',
    '/settings/login',
  ])('keeps the in-app path %s', (path) => {
    expect(safeRedirect(path)).toBe(path)
  })

  it.each([
    ['a protocol-relative address', '//evil.example.com/alerts'],
    ['a backslash that browsers read as protocol-relative', '/\\evil.example.com'],
    ['an absolute address', 'https://evil.example.com/alerts'],
    ['a javascript: address', 'javascript:alert(1)'],
    ['a relative path', 'alerts'],
    ['an empty string', ''],
    ['the login page itself', '/login'],
    ['the login page with its own query', '/login?redirect=%2Falerts'],
    ['a tab that browsers strip into a protocol-relative address', '/\t/evil.example.com'],
    ['a newline that browsers strip into a protocol-relative address', '/\n/evil.example.com'],
    ['a space', '/a b'],
    ['a trailing newline', '/x\n'],
    ['a NUL control character', '/x\u0000y'],
    ['a backslash later in the path', '/alerts\\..\\evil'],
    ['the login page in upper case', '/LOGIN'],
    ['the login page in mixed case', '/Login'],
    ['the login page with a trailing slash', '/login/'],
    ['the login page with a query', '/login?x=1'],
    ['the login page with a fragment', '/login#a'],
    ['the login page with a trailing slash and a query', '/LOGIN/?redirect=%2Falerts'],
  ])('falls back to /dashboard for %s', (_label, raw) => {
    expect(safeRedirect(raw)).toBe('/dashboard')
  })

  it.each([
    ['undefined', undefined],
    ['null', null],
    ['a number', 42],
    ['an array of paths', ['/alerts']],
    ['an object', { to: '/alerts' }],
  ])('falls back to /dashboard for a value that is not a string: %s', (_label, raw) => {
    expect(safeRedirect(raw)).toBe('/dashboard')
  })
})

describe('loginReasonMessage (behaviour 17)', () => {
  it.each([
    ['session-changed', '其他标签页的登录状态已变更，本页已清空旧会话，请重新登录。'],
    ['signed-out', '你已退出登录。'],
    ['expired', '登录已过期，请重新登录。'],
    ['unavailable', '暂时连不上服务，无法确认登录状态。服务恢复后刷新页面即可继续，也可以重新登录。'],
  ] as const)('explains why the user is asked to sign in for reason %s', (reason, message) => {
    expect(loginReasonMessage(reason)).toBe(message)
  })

  it.each([
    ['an unknown reason', 'hacked'],
    ['a reason in the wrong case', 'EXPIRED'],
    ['a number', 42],
    ['null', null],
    ['an array', ['expired']],
  ])('has nothing to say for %s', (_label, reason) => {
    expect(loginReasonMessage(reason)).toBeUndefined()
  })

  it('has nothing to say without a reason', () => {
    expect(loginReasonMessage(undefined)).toBeUndefined()
  })
})
