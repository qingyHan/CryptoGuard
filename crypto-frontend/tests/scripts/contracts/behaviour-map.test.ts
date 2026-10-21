import { describe, expect, it } from 'vitest'

import {
  checkBehaviourMap,
  citedBehaviours,
  declaredBehaviours,
  type Behaviour,
  type Citation,
} from '../../../scripts/contracts/behaviour-map.ts'

const CONTRACT = `### 7. 测试揭示的必须行为
- **B-D7-01** 全局健康：五服务全 healthy 才 success。
- **B-D7-02** 单源失败→降级条幅。
  - 一条续行，不是新的行为：**B-D7-99** 不算声明
- **B-D7-17** AnimatedNumber：首次不动画。有意变更 → 09 M39：数字直接更新，不做动画。
- 普通条目没有编号
### 8. 缺陷
- **B-M7-01** 行情：列表状态。
`

const as = (id: string, changedBy?: string): Citation => ({ id, changedBy })

describe('declaredBehaviours', () => {
  it('reads the numbers that open a bullet, in the order written, with the decision that changed them', () => {
    expect(declaredBehaviours(CONTRACT)).toEqual([
      { id: 'B-D7-01', changedBy: undefined },
      { id: 'B-D7-02', changedBy: undefined },
      { id: 'B-D7-17', changedBy: 'M39' },
      { id: 'B-M7-01', changedBy: undefined },
    ])
  })
})

describe('citedBehaviours', () => {
  it('reads every bracketed number in a test file, in names and comments alike, with any decision it names', () => {
    const source = `it('degrades one source [B-D7-02]', () => {})\n// covers [B-D7-01] and [B-D7-17→M39]\nconst note = 'B-D7-03 without brackets'`
    expect(citedBehaviours(source)).toEqual([as('B-D7-02'), as('B-D7-01'), as('B-D7-17', 'M39')])
  })
})

describe('checkBehaviourMap', () => {
  const declared: Behaviour[] = [
    { id: 'B-D7-01', changedBy: undefined },
    { id: 'B-D7-02', changedBy: undefined },
    { id: 'B-M7-01', changedBy: undefined },
  ]

  it('holds when every behaviour in scope is cited', () => {
    const citations = new Map([
      ['tests/a.test.ts', [as('B-D7-01')]],
      ['tests/b.test.ts', [as('B-D7-02'), as('B-D7-01')]],
    ])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([])
  })

  it('names each behaviour in scope that no test cites, and leaves out-of-scope ones alone', () => {
    const citations = new Map([['tests/a.test.ts', [as('B-D7-01')]]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([
      'B-D7-02 is in scope but no test cites it.',
    ])
  })

  it('refuses a citation of a behaviour no contract declares', () => {
    const citations = new Map([['tests/a.test.ts', [as('B-D7-01'), as('B-D7-02'), as('B-D7-07')]]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([
      'tests/a.test.ts cites B-D7-07, which no contract declares.',
    ])
  })

  it('refuses a number declared twice and a scope with nothing under it', () => {
    expect(
      checkBehaviourMap({
        declared: [...declared, { id: 'B-D7-01', changedBy: undefined }],
        scope: ['C-A7'],
        citations: new Map(),
      }),
    ).toEqual([
      'B-D7-01 is declared more than once.',
      'The scope names C-A7, but no contract declares a behaviour under it.',
    ])
  })

  it('does not let a prefix match a longer one', () => {
    const citations = new Map([['tests/a.test.ts', [as('B-D7-01'), as('B-D7-02')]]])
    expect(checkBehaviourMap({ declared, scope: ['B-D'], citations })).toEqual([
      'The scope names B-D, but no contract declares a behaviour under it.',
    ])
  })
})

describe('checkBehaviourMap · behaviours changed on purpose', () => {
  const declared: Behaviour[] = [
    { id: 'B-D7-01', changedBy: undefined },
    { id: 'B-D7-17', changedBy: 'M39' },
  ]

  it('holds when a changed behaviour is cited as its new behaviour', () => {
    const citations = new Map([['tests/a.test.ts', [as('B-D7-01'), as('B-D7-17', 'M39')]]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([])
  })

  it('refuses a citation of a changed behaviour as written, which would claim the old behaviour is checked', () => {
    const citations = new Map([['tests/a.test.ts', [as('B-D7-01'), as('B-D7-17')]]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([
      'tests/a.test.ts cites B-D7-17 as written, but it was changed by M39; a test of the new behaviour cites [B-D7-17→M39].',
      'B-D7-17 was changed by M39, but no test cites [B-D7-17→M39].',
    ])
  })

  it('refuses a change the contract does not record, or one it records under another decision', () => {
    const citations = new Map([['tests/a.test.ts', [as('B-D7-01', 'M40'), as('B-D7-17', 'M41')]]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([
      'tests/a.test.ts cites B-D7-01→M40, but the contract records no change to B-D7-01.',
      'tests/a.test.ts cites B-D7-17→M41, but the contract records the change as M39.',
      'B-D7-01 is in scope but no test cites it.',
      'B-D7-17 was changed by M39, but no test cites [B-D7-17→M39].',
    ])
  })
})
