import { describe, expect, it } from 'vitest'
import { parseRollingTrustSnapshot } from './market'

const current = {
  status: 'CURRENT',
  score: 0.8,
  effectiveFactor: 0.8,
  windowEnd: 1000,
  evaluatedAt: 2000,
  maxAgeMs: 1000
}

describe('滚动信任快照资格', () => {
  it('保留边界时刻及真实零分，不把因子当成概率', () => {
    expect(parseRollingTrustSnapshot(current)).toMatchObject({ status: 'CURRENT', score: 0.8 })
    expect(parseRollingTrustSnapshot({ ...current, score: 0, effectiveFactor: 0 })).toMatchObject({
      status: 'CURRENT',
      score: 0
    })
  })

  it.each([
    undefined,
    null,
    {},
    { ...current, score: null },
    { ...current, score: true },
    { ...current, evaluatedAt: 2001 },
    { ...current, windowEnd: 2001 },
    { ...current, maxAgeMs: 0 },
    { ...current, effectiveFactor: 1 }
  ])('不信任缺失或自相矛盾的 CURRENT：%j', (value) => {
    expect(parseRollingTrustSnapshot(value)).toMatchObject({
      status: 'UNKNOWN',
      score: null,
      effectiveFactor: null
    })
  })

  it.each(['MISSING', 'INVALID', 'FUTURE', 'STALE', 'ERROR'])(
    '保留 %s 原因但删除无资格分数',
    (status) => {
      expect(parseRollingTrustSnapshot({ ...current, status, effectiveFactor: 1 })).toMatchObject({
        status,
        score: null,
        effectiveFactor: 1
      })
    }
  )

  it('未知资格不因携带默认因子而成为有效评分', () => {
    expect(
      parseRollingTrustSnapshot({ status: 'OTHER', score: 1, effectiveFactor: 1 })
    ).toMatchObject({ status: 'UNKNOWN', score: null, effectiveFactor: null })
  })
})
