/**
 * Last setup file of every Vitest project. The matchers that judge a test are fixed once the shared
 * setup (tests/support/setup.ts, which adds jest-dom's matchers) has run: a test file that redefines
 * `toBe` (`expect.extend`, chai's `overwriteMethod`, a chai plugin) or adds an equality tester that
 * calls everything equal would turn a failing assertion into a pass. So, once setup has run, the
 * matchers are locked (read-only and not redefinable) and the tester list is frozen, which makes any
 * such write throw where it happens; and the matchers and testers are compared with this moment
 * before and after every test, which catches what the lock cannot see (a matcher added or removed).
 *
 * Vitest registers some of its own matchers again whenever it creates a test's own `expect` (the one
 * a concurrent test takes from its context). Which ones is learned here, by creating one such expect,
 * rather than listed by hand; those few are neither locked nor compared, and only the red line
 * `no-test-result-tampering` (which forbids `expect.extend` in tests) protects them.
 */
import { afterEach, beforeEach, chai, createExpect } from 'vitest'

import { matcherGuard } from './result-guards.ts'

/** Where Vitest, like Jest, keeps the shared matcher state; see `expect.addEqualityTesters`. */
const MATCHER_STATE = Symbol.for('$$jest-matchers-object')

const prototype: object = chai.Assertion.prototype
const descriptors = (): Map<string | symbol, PropertyDescriptor | undefined> =>
  new Map(Reflect.ownKeys(prototype).map((key) => [key, Object.getOwnPropertyDescriptor(prototype, key)]))
const before = descriptors()
createExpect()
const reregistered = new Set(
  [...descriptors()]
    .filter(([key, descriptor]) => before.get(key)?.value !== descriptor?.value)
    .map(([key]) => String(key)),
)

const testers = (): unknown => {
  const state: unknown = Reflect.get(globalThis, MATCHER_STATE)
  return typeof state === 'object' && state !== null ? Reflect.get(state, 'customEqualityTesters') : undefined
}

// Every other matcher is locked as well, so a test that replaces one and restores it before the
// after-hooks (where the comparison runs) fails at the write itself. The tester list is frozen for
// the same reason; Vitest never adds to it after setup.
for (const key of Reflect.ownKeys(prototype)) {
  if (reregistered.has(String(key))) continue
  const descriptor = Object.getOwnPropertyDescriptor(prototype, key)
  if (descriptor === undefined) continue
  const locked = 'value' in descriptor ? { ...descriptor, writable: false } : descriptor
  Object.defineProperty(prototype, key, { ...locked, configurable: false })
}
const list = testers()
if (Array.isArray(list)) Object.freeze(list)

// Recorded after locking, so the comparison starts from the locked state.
const verify = matcherGuard(prototype, testers, reregistered)

beforeEach(() => {
  verify()
})
afterEach(() => {
  verify()
})
