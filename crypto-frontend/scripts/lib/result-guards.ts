/**
 * Runtime guards on the runners' own record of a test result. Both runners write a failure into that
 * record before the after-hooks run, so code running later in the same test (a hook, a fixture, a
 * helper it calls) could otherwise rewrite the failure into a pass, however that code is spelled. The
 * guards turn the record's status into an accessor that refuses to leave a failed state, so such a
 * write throws and the test fails all the same. The red line `no-test-result-tampering` reports the
 * known spellings before they run; these guards are what holds when a spelling is new.
 *
 * The matchers that judge a test are guarded the same way: once the shared setup has added its
 * matchers, any matcher replaced, added or removed (`expect.extend`, chai's `overwriteMethod` or a
 * plugin) and any equality tester added is reported before and after every test.
 *
 * Vitest: installed from scripts/lib/vitest-guards.ts and scripts/lib/vitest-matchers-guard.ts.
 * Playwright: installed by the auto fixture in tests/e2e/fixtures.ts, which every spec imports `test` from.
 */

/** The part of a Vitest test task the guard needs. */
export interface VitestTaskRecord {
  result?: { state: string } | undefined
}

/** The part of Playwright's TestInfo the guard needs. */
export interface PlaywrightTestRecord {
  status?: string | undefined
  expectedStatus: string
}

/**
 * Taken when the module loads, which is before any test module: a test that later replaces
 * `Object.defineProperty` cannot stop the guards from being installed.
 */
const { defineProperty, getOwnPropertyDescriptor, getPrototypeOf } = Object
const { ownKeys } = Reflect

/** Defines `key` on `target` as a non-configurable accessor that passes every write through `check`. */
function guardProperty<T>(target: object, key: string, initial: T, check: (current: T, next: T) => void): void {
  let current = initial
  defineProperty(target, key, {
    get: () => current,
    set: (next: T) => {
      check(current, next)
      current = next
    },
    enumerable: true,
    configurable: false,
  })
}

/** A failed Vitest result stays failed: neither its state nor the whole result can be replaced by a pass. */
export function guardVitestResult(task: VitestTaskRecord): void {
  const guardState = (result: { state: string }): void => {
    guardProperty(result, 'state', result.state, (current, next) => {
      if (current === 'fail' && next !== 'fail') throw new Error(`A failed test cannot be marked "${next}".`)
    })
  }
  const { result } = task
  if (result !== undefined) guardState(result)
  guardProperty(task, 'result', result, (current, next) => {
    if (current?.state === 'fail' && next?.state !== 'fail') throw new Error('A failed test result cannot be replaced.')
    if (next !== undefined) guardState(next)
  })
}

/** A failed, timed-out or interrupted Playwright test stays so, and its expected status stays "passed". */
export function guardPlaywrightResult(info: PlaywrightTestRecord): void {
  // Playwright may refine one failure into another (a timeout that also failed), never into a pass or skip.
  guardProperty(info, 'status', info.status, (current, next) => {
    const failed = current !== undefined && current !== 'passed' && current !== 'skipped'
    if (failed && (next === 'passed' || next === 'skipped'))
      throw new Error(`A ${current} test cannot be marked "${next}".`)
  })
  guardProperty(info, 'expectedStatus', info.expectedStatus, (current, next) => {
    if (next !== current) throw new Error('A test’s expected status cannot change while it runs.')
  })
}

const sameDescriptor = (a: PropertyDescriptor | undefined, b: PropertyDescriptor | undefined): boolean =>
  a?.value === b?.value && a?.get === b?.get && a?.set === b?.set && a?.writable === b?.writable

/**
 * Records the matchers on `prototype` and the equality-tester list `testers()` returns, and gives back
 * a check that throws when either has changed since. `reregistered` names the matchers the runner
 * itself defines again whenever it creates a test's own `expect`.
 */
export function matcherGuard(prototype: object, testers: () => unknown, reregistered: ReadonlySet<string>): () => void {
  const names = (): (string | symbol)[] => ownKeys(prototype).filter((key) => !reregistered.has(String(key)))
  const recorded = new Map(names().map((key) => [key, getOwnPropertyDescriptor(prototype, key)]))
  const parent: unknown = getPrototypeOf(prototype)
  const list = testers()
  const length = Array.isArray(list) ? list.length : -1
  if (length === -1) throw new Error('The equality-tester list was not found; the matcher guard must be updated.')
  return () => {
    const current = names()
    for (const key of new Set([...recorded.keys(), ...current])) {
      if (!sameDescriptor(recorded.get(key), getOwnPropertyDescriptor(prototype, key))) {
        throw new Error(`The matcher "${String(key)}" was changed after setup.`)
      }
    }
    if (getPrototypeOf(prototype) !== parent) throw new Error('The assertion prototype was replaced after setup.')
    const now = testers()
    if (now !== list || !Array.isArray(now) || now.length !== length) {
      throw new Error('Equality testers were changed after setup.')
    }
  }
}
