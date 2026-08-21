import { describe, expect, it } from 'vitest'
import { createRefreshBackoff } from './refreshBackoff'

describe('refreshBackoff', () => {
  it('失败后在冷却窗口内拒绝重复续签', () => {
    let now = 1_000
    const backoff = createRefreshBackoff({ cooldownMs: 30_000, now: () => now })

    backoff.recordFailure()

    expect(backoff.canAttempt()).toBe(false)
    expect(backoff.remainingMs()).toBe(30_000)
    now += 29_999
    expect(backoff.canAttempt()).toBe(false)
    now += 1
    expect(backoff.canAttempt()).toBe(true)
  })

  it('成功后立即解除既有冷却', () => {
    const backoff = createRefreshBackoff({ now: () => 5_000 })
    backoff.recordFailure()

    backoff.recordSuccess()

    expect(backoff.canAttempt()).toBe(true)
    expect(backoff.remainingMs()).toBe(0)
  })

  it('对异常配置施加最小一秒边界', () => {
    let now = 10_000
    const backoff = createRefreshBackoff({ cooldownMs: -1, now: () => now })

    backoff.recordFailure()
    now += 999

    expect(backoff.canAttempt()).toBe(false)
    now += 1
    expect(backoff.canAttempt()).toBe(true)
  })
})
