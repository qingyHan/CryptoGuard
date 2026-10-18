import { describe, expect, it } from 'vitest'

import { summarise } from '../../../scripts/checks/test-results.ts'

describe('test-run summary', () => {
  it('lists Vitest tests that were skipped or left as to-do', () => {
    const report = {
      numTotalTests: 3,
      numPendingTests: 1,
      numTodoTests: 1,
      testResults: [
        {
          name: 'tests/app/a.test.ts',
          assertionResults: [
            { fullName: 'a runs', status: 'passed' },
            // A skip ends up here however it was written, `({ skip }) => skip()` included.
            { fullName: 'a skips', status: 'skipped' },
            { fullName: 'a later', status: 'todo' },
          ],
        },
      ],
    }
    expect(summarise('vitest', report)).toEqual({
      total: 3,
      notRun: ['tests/app/a.test.ts › a skips (skipped)', 'tests/app/a.test.ts › a later (todo)'],
    })
  })

  it('lists Playwright tests that were skipped, through nested suites', () => {
    const report = {
      stats: { expected: 1, skipped: 1, unexpected: 0, flaky: 0 },
      suites: [
        {
          title: 'not-found.spec.ts',
          specs: [{ title: 'renders', tests: [{ status: 'expected', expectedStatus: 'passed' }] }],
          suites: [
            {
              title: 'dark theme',
              specs: [{ title: 'axe', tests: [{ status: 'skipped', expectedStatus: 'skipped' }] }],
            },
          ],
        },
      ],
    }
    expect(summarise('playwright', report)).toEqual({
      total: 2,
      notRun: ['not-found.spec.ts › dark theme › axe (skipped)'],
    })
  })

  // testInfo.fail() turns a failing assertion into an "expected" result.
  it('lists Playwright tests that were declared to be expected failures', () => {
    const report = {
      stats: { expected: 1, skipped: 0, unexpected: 0, flaky: 0 },
      suites: [
        { title: 'a.spec.ts', specs: [{ title: 'flips', tests: [{ status: 'expected', expectedStatus: 'failed' }] }] },
      ],
    }
    expect(summarise('playwright', report)).toEqual({ total: 1, notRun: ['a.spec.ts › flips (expected to fail)'] })
  })

  it('refuses a report whose counters disagree with the per-test statuses', () => {
    const vitest = {
      numTotalTests: 1,
      numPendingTests: 1,
      numTodoTests: 0,
      testResults: [{ name: 'a', assertionResults: [{ fullName: 'x', status: 'passed' }] }],
    }
    expect(() => summarise('vitest', vitest)).toThrow('counters do not match')
    const playwright = { stats: { expected: 0, skipped: 1, unexpected: 0, flaky: 0 }, suites: [] }
    expect(() => summarise('playwright', playwright)).toThrow('does not match')
  })

  it('refuses a report of an unexpected shape', () => {
    expect(() => summarise('vitest', { tests: [] })).toThrow(/numTotalTests/)
  })
})
