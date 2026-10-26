import { describe, expect, it } from 'vitest'

import { LoginFailure, loginFailureMessage } from '@/domains/session/model/login-failure'

describe('LoginFailure', () => {
  it('carries its kind, message and trace id', () => {
    const failure = new LoginFailure('unavailable', 'Service Unavailable', 'trace-503')

    expect(failure).toBeInstanceOf(Error)
    expect(failure.name).toBe('LoginFailure')
    expect(failure.kind).toBe('unavailable')
    expect(failure.message).toBe('Service Unavailable')
    expect(failure.traceId).toBe('trace-503')
  })

  it('has no trace id unless one is given', () => {
    expect(new LoginFailure('rejected', '认证失败').traceId).toBeUndefined()
  })
})

describe('loginFailureMessage (behaviour 14)', () => {
  it.each([
    ['rejected', '用户名或密码不正确'],
    ['unreachable', '无法连接服务器，请检查网络后重试'],
    ['throttled', '尝试次数过多，请稍后再试'],
    ['session-changed', '其他标签页刚刚变更了登录状态，请重新提交'],
  ] as const)('explains %s in its own words, whatever the server said', (kind, text) => {
    expect(loginFailureMessage(new LoginFailure(kind, 'server wording', 'trace-x'))).toBe(text)
  })

  it.each([
    ['unavailable', '服务暂时不可用，请稍后再试'],
    ['malformed', '服务返回的数据格式异常，请联系管理员'],
  ] as const)('quotes the trace id for %s when there is one', (kind, text) => {
    expect(loginFailureMessage(new LoginFailure(kind, 'ignored', 'trace-42'))).toBe(`${text}（追踪号 trace-42）`)
  })

  it.each([
    ['unavailable', '服务暂时不可用，请稍后再试'],
    ['malformed', '服务返回的数据格式异常，请联系管理员'],
  ] as const)('mentions no trace id for %s without one', (kind, text) => {
    const message = loginFailureMessage(new LoginFailure(kind, 'ignored'))

    expect(message).toBe(text)
    expect(message).not.toContain('追踪号')
  })

  it("shows the server's own message for any other failure", () => {
    expect(loginFailureMessage(new LoginFailure('other', '账号已被停用，请联系管理员'))).toBe(
      '账号已被停用，请联系管理员',
    )
  })

  it('falls back to a generic message when the server gave none', () => {
    expect(loginFailureMessage(new LoginFailure('other', ''))).toBe('登录失败，请稍后再试')
  })

  it('quotes the trace id with the generic message', () => {
    expect(loginFailureMessage(new LoginFailure('other', '', 'trace-7'))).toBe('登录失败，请稍后再试（追踪号 trace-7）')
  })
})
