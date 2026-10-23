/**
 * The `test` every spec imports. Its auto fixture guards Playwright's record of each test's result
 * before the test and its hooks run (scripts/lib/result-guards.ts), so no hook, fixture or helper can
 * turn a failure into a pass. Its second auto fixture fails a test whose pages asked the API for anything
 * no sample answered, unless the test names that path in `unansweredApi`: such a request reaches the
 * preview proxy and fails (nothing listens behind it), so the page would be checked in a failure state
 * the test never meant. Shared fixtures for the specs are added here.
 */
import { expect, test as base } from '@playwright/test'

import { guardPlaywrightResult } from '../../scripts/lib/result-guards.ts'

interface Fixtures {
  resultGuard: undefined
  /** API path prefixes the test leaves unanswered on purpose (`test.use({ unansweredApi: [...] })`). */
  unansweredApi: readonly string[]
  apiGuard: undefined
}

export const test = base.extend<Fixtures>({
  resultGuard: [
    // Playwright requires the fixtures argument to be destructured, even when no fixture is used
    // (`no-empty-pattern` is off for e2e/ in .oxlintrc.json for this reason; so is `rules-of-hooks`,
    // which takes the fixture callback `use` for React's hook — there is no React under e2e/).
    async ({}, use, testInfo) => {
      guardPlaywrightResult(testInfo)
      await use(undefined)
    },
    { auto: true },
  ],
  unansweredApi: [[], { option: true }],
  apiGuard: [
    async ({ context, unansweredApi }, use) => {
      const unanswered = new Set<string>()
      // On the context, before the test's own routes, so it covers every tab and runs only for what none
      // of the test's routes (page routes come first, then later context routes) answered.
      await context.route('**/api/**', async (route) => {
        const { pathname } = new URL(route.request().url())
        if (!unansweredApi.some((prefix) => pathname.startsWith(prefix))) {
          unanswered.add(`${route.request().method()} ${pathname}`)
        }
        await route.fallback()
      })
      await use(undefined)
      expect([...unanswered].toSorted(), 'API requests that no sample answered').toEqual([])
    },
    { auto: true },
  ],
})
