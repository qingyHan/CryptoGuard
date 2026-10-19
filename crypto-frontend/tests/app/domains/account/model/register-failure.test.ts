import { describe, expect, it } from 'vitest'

import { RegisterFailure, registerFailureMessage } from '@/domains/account'

describe('registerFailureMessage', () => {
  it.each([
    [new RegisterFailure('rejected', '用户名已存在'), '用户名已存在'],
    [new RegisterFailure('rejected', ''), '注册信息不符合要求，请检查后重试'],
    [new RegisterFailure('unreachable', ''), '无法连接服务器，请检查网络后重试'],
    [new RegisterFailure('throttled', ''), '尝试次数过多，请稍后再试'],
    [new RegisterFailure('unavailable', '', 'trace-9'), '服务暂时不可用，请稍后再试（追踪号 trace-9）'],
    [new RegisterFailure('unavailable', ''), '服务暂时不可用，请稍后再试'],
    [new RegisterFailure('malformed', '', 'trace-3'), '服务返回的数据格式异常，请联系管理员（追踪号 trace-3）'],
    [new RegisterFailure('other', 'stack detail'), '注册失败，请稍后再试'],
  ])('explains %o', (failure, text) => {
    expect(registerFailureMessage(failure)).toBe(text)
  })

  it('is an Error named after itself', () => {
    const failure = new RegisterFailure('other', '')
    expect(failure).toBeInstanceOf(Error)
    expect(failure.name).toBe('RegisterFailure')
  })
})
