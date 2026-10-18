import { describe, expect, it } from 'vitest'

import {
  guardPlaywrightResult,
  guardVitestResult,
  matcherGuard,
  type PlaywrightTestRecord,
  type VitestTaskRecord,
} from '../../../scripts/lib/result-guards.ts'

describe('guardVitestResult', () => {
  it('lets a running test pass or fail, and a failed one stay failed', () => {
    const task: VitestTaskRecord = { result: { state: 'run' } }
    guardVitestResult(task)
    if (task.result === undefined) throw new Error('the guard dropped the result')
    task.result.state = 'fail'
    task.result.state = 'fail'
    expect(task.result.state).toBe('fail')
    const passing: VitestTaskRecord = { result: { state: 'run' } }
    guardVitestResult(passing)
    if (passing.result === undefined) throw new Error('the guard dropped the result')
    passing.result.state = 'pass'
    expect(passing.result.state).toBe('pass')
  })

  it('refuses to turn a failed state into any other', () => {
    const task: VitestTaskRecord = { result: { state: 'fail' } }
    guardVitestResult(task)
    const { result } = task
    expect(() => Object.assign(result ?? {}, { state: 'pass' })).toThrow('A failed test cannot be marked "pass".')
    expect(() => Reflect.defineProperty(result ?? {}, 'state', { value: 'pass' })).not.toThrow()
    expect(result?.state).toBe('fail')
  })

  it('refuses to replace a failed result, and guards a result that replaces a running one', () => {
    const task: VitestTaskRecord = { result: { state: 'fail' } }
    guardVitestResult(task)
    expect(() => Object.assign(task, { result: { state: 'pass' } })).toThrow('A failed test result cannot be replaced.')
    expect(() => Object.assign(task, { result: undefined })).toThrow('A failed test result cannot be replaced.')
    const fresh: VitestTaskRecord = {}
    guardVitestResult(fresh)
    fresh.result = { state: 'fail' }
    expect(() => Object.assign(fresh.result ?? {}, { state: 'pass' })).toThrow('A failed test cannot be marked "pass".')
  })
})

describe('guardPlaywrightResult', () => {
  it('lets a passing test fail or time out, and one failure refine into another', () => {
    const info: PlaywrightTestRecord = { status: 'passed', expectedStatus: 'passed' }
    guardPlaywrightResult(info)
    info.status = 'failed'
    info.status = 'timedOut'
    expect(info.status).toBe('timedOut')
  })

  it.each(['failed', 'timedOut', 'interrupted'])('refuses to mark a %s test passed or skipped', (status) => {
    const info: PlaywrightTestRecord = { status, expectedStatus: 'passed' }
    guardPlaywrightResult(info)
    expect(() => Object.assign(info, { status: 'passed' })).toThrow(`A ${status} test cannot be marked "passed".`)
    expect(() => Object.assign(info, { status: 'skipped' })).toThrow(`A ${status} test cannot be marked "skipped".`)
  })

  it('refuses to change the expected status', () => {
    const info: PlaywrightTestRecord = { status: 'passed', expectedStatus: 'passed' }
    guardPlaywrightResult(info)
    expect(() => Object.assign(info, { expectedStatus: 'failed' })).toThrow('expected status cannot change')
    info.expectedStatus = 'passed'
    expect(info.expectedStatus).toBe('passed')
  })
})

const toBe = (): boolean => true

const setup = (): { proto: Record<string, unknown>; testers: unknown[]; verify: () => void } => {
  const proto: Record<string, unknown> = { toBe, toSatisfy: toBe }
  const testers: unknown[] = []
  return { proto, testers, verify: matcherGuard(proto, () => testers, new Set(['toSatisfy'])) }
}

describe('matcherGuard', () => {
  it('passes while nothing changes, and ignores the matchers the runner registers again', () => {
    const { proto, verify } = setup()
    verify()
    proto['toSatisfy'] = () => false
    expect(verify).not.toThrow()
  })

  it.each([
    ['replaced', (proto: Record<string, unknown>): void => void Object.assign(proto, { toBe: () => false })],
    ['added', (proto: Record<string, unknown>): void => void Object.assign(proto, { toPass: toBe })],
    ['removed', (proto: Record<string, unknown>): void => void Reflect.deleteProperty(proto, 'toBe')],
  ])('reports a matcher %s after setup', (_, change) => {
    const { proto, verify } = setup()
    change(proto)
    expect(verify).toThrow('was changed after setup')
  })

  it('reports a replaced prototype and changed equality testers', () => {
    const swapped = setup()
    Object.setPrototypeOf(swapped.proto, { toBe })
    expect(swapped.verify).toThrow('The assertion prototype was replaced after setup.')
    const added = setup()
    added.testers.push(() => true)
    expect(added.verify).toThrow('Equality testers were changed after setup.')
  })

  it('refuses to start without the equality-tester list', () => {
    expect(() => matcherGuard({}, () => undefined, new Set())).toThrow('equality-tester list was not found')
  })
})
