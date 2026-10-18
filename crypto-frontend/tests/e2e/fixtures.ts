/**
 * The `test` every spec imports. Its auto fixture guards Playwright's record of each test's result
 * before the test and its hooks run (scripts/lib/result-guards.ts), so no hook, fixture or helper can
 * turn a failure into a pass. Shared fixtures for the specs are added here.
 */
import { test as base } from '@playwright/test'

import { guardPlaywrightResult } from '../../scripts/lib/result-guards.ts'

export const test = base.extend<{ resultGuard: undefined }>({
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
})
