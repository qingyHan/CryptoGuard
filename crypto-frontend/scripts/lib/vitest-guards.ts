/**
 * Setup file for every Vitest project. A test may not turn itself into an expected failure at run
 * time: Vitest reads `task.fails` after the test function has run, so `Object.assign(task, { fails:
 * true })` inside a test would turn a failing assertion into a pass (B0-审查-4 应修-2). The flag is
 * frozen before each test, so any such write throws and fails the test. `it.fails` written in the
 * source is caught by the red-line check instead.
 */
import { beforeEach } from 'vitest'

beforeEach(({ task }) => {
  Object.defineProperty(task, 'fails', { value: task.fails, writable: false, configurable: false })
})
