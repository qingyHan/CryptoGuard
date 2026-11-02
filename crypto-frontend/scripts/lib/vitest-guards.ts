/**
 * First setup file of every Vitest project; it guards the runner's record of each test before the test
 * runs. A test may not turn itself into an expected failure: Vitest reads `task.fails` after the test
 * function has run, so `Object.assign(task, { fails: true })` inside a test would turn a failing
 * assertion into a pass. Nor may anything rewrite a failure afterwards: Vitest records `fail` before
 * the after-hooks run, and a hook could set it back to `pass`. Both writes throw here and fail the
 * test. `it.fails` written in the source is caught by the red-line check instead.
 */
import { beforeEach } from 'vitest'

import { guardVitestResult } from './result-guards.ts'

// Taken before any test module loads, so a test that replaces Object.defineProperty changes nothing here.
const { defineProperty } = Object

beforeEach(({ task }) => {
  defineProperty(task, 'fails', { value: task.fails, writable: false, configurable: false })
  guardVitestResult(task)
})
