import { describe, expect, it } from 'vitest'

import { checkBehaviourMap, citedBehaviours, declaredBehaviours } from '../../../scripts/contracts/behaviour-map.ts'

const CONTRACT = `### 7. 测试揭示的必须行为
- **B-D7-01** 全局健康：五服务全 healthy 才 success。
- **B-D7-02** 单源失败→降级条幅。
  - 一条续行，不是新的行为：**B-D7-99** 不算声明
- 普通条目没有编号
### 8. 缺陷
- **B-M7-01** 行情：列表状态。
`

describe('declaredBehaviours', () => {
  it('reads the numbers that open a bullet, in the order written, and nothing else', () => {
    expect(declaredBehaviours(CONTRACT)).toEqual(['B-D7-01', 'B-D7-02', 'B-M7-01'])
  })
})

describe('citedBehaviours', () => {
  it('reads every bracketed number in a test file, in names and comments alike', () => {
    const source = `it('degrades one source [B-D7-02]', () => {})\n// covers [B-D7-01] and [B-M7-01]\nconst note = 'B-D7-03 without brackets'`
    expect(citedBehaviours(source)).toEqual(['B-D7-02', 'B-D7-01', 'B-M7-01'])
  })
})

describe('checkBehaviourMap', () => {
  const declared = ['B-D7-01', 'B-D7-02', 'B-M7-01']

  it('holds when every behaviour in scope is cited', () => {
    const citations = new Map([
      ['tests/a.test.ts', ['B-D7-01']],
      ['tests/b.test.ts', ['B-D7-02', 'B-D7-01']],
    ])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([])
  })

  it('names each behaviour in scope that no test cites, and leaves out-of-scope ones alone', () => {
    const citations = new Map([['tests/a.test.ts', ['B-D7-01']]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([
      'B-D7-02 is in scope but no test cites it.',
    ])
  })

  it('refuses a citation of a behaviour no contract declares', () => {
    const citations = new Map([['tests/a.test.ts', ['B-D7-01', 'B-D7-02', 'B-D7-07']]])
    expect(checkBehaviourMap({ declared, scope: ['B-D7'], citations })).toEqual([
      'tests/a.test.ts cites B-D7-07, which no contract declares.',
    ])
  })

  it('refuses a number declared twice and a scope with nothing under it', () => {
    expect(checkBehaviourMap({ declared: [...declared, 'B-D7-01'], scope: ['C-A7'], citations: new Map() })).toEqual([
      'B-D7-01 is declared more than once.',
      'The scope names C-A7, but no contract declares a behaviour under it.',
    ])
  })

  it('does not let a prefix match a longer one', () => {
    const citations = new Map([['tests/a.test.ts', ['B-D7-01', 'B-D7-02']]])
    expect(checkBehaviourMap({ declared, scope: ['B-D'], citations })).toEqual([
      'The scope names B-D, but no contract declares a behaviour under it.',
    ])
  })
})
