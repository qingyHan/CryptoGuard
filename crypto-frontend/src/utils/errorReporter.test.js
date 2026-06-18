import { describe, it, expect, beforeEach, vi, afterEach } from 'vitest'
import { reportFrontendError, getRecentErrors, clearErrorBuffer } from './errorReporter'

describe('errorReporter', () => {
  let warnSpy

  beforeEach(() => {
    clearErrorBuffer()
    delete window.Sentry
    warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {})
  })

  afterEach(() => {
    warnSpy.mockRestore()
    delete window.Sentry
  })

  it('结构化记录错误并写入有界缓冲', () => {
    reportFrontendError('vue', new Error('boom'), { info: 'Comp' })
    const recent = getRecentErrors()
    expect(recent).toHaveLength(1)
    expect(recent[0].scope).toBe('vue')
    expect(recent[0].message).toBe('boom')
    expect(recent[0].extra).toEqual({ info: 'Comp' })
    expect(recent[0].ts).toBeTruthy()
  })

  it('非 Error 入参也能安全字符串化', () => {
    reportFrontendError('unhandledrejection', 'string reason')
    expect(getRecentErrors()[0].message).toBe('string reason')
  })

  it('同一签名错误在窗口期内只向下游上报一次（去重）', () => {
    const captureException = vi.fn()
    window.Sentry = { captureException }

    const err = new Error('repeat')
    reportFrontendError('window.onerror', err)
    reportFrontendError('window.onerror', err)
    reportFrontendError('window.onerror', err)

    // 下游（Sentry）只在首次调用
    expect(captureException).toHaveBeenCalledTimes(1)
    // 缓冲仍保留每次（便于排查最新状态）
    expect(getRecentErrors().length).toBe(3)
  })

  it('不同 scope 视为不同签名，分别上报', () => {
    const captureException = vi.fn()
    window.Sentry = { captureException }
    reportFrontendError('vue', new Error('same-msg'))
    reportFrontendError('window.onerror', new Error('same-msg'))
    expect(captureException).toHaveBeenCalledTimes(2)
  })

  it('缓冲容量有界（最多 50 条）', () => {
    for (let i = 0; i < 60; i++) {
      reportFrontendError('loop', new Error('e' + i))
    }
    expect(getRecentErrors().length).toBeLessThanOrEqual(50)
  })
})
