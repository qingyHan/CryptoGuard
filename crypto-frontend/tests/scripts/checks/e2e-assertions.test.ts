import { describe, expect, it } from 'vitest'

import {
  countTests,
  findFixtureProblems,
  findImportProblems,
  findTestsWithoutAssertions,
  unguardedTestProblems,
} from '../../../scripts/checks/e2e-assertions.ts'

describe('end-to-end assertion check', () => {
  it('reports a test that only drives the page, with its title and line', () => {
    const source = [
      "import { expect, test } from '@playwright/test'",
      '',
      "test('打开页面', async ({ page }) => {",
      "  await page.goto('/')",
      '})',
      "test('asserts', async ({ page }) => {",
      "  await expect(page).toHaveTitle('CryptoGuard')",
      '})',
    ].join('\n')
    expect(findTestsWithoutAssertions(source)).toEqual([{ title: '打开页面', line: 3 }])
  })

  it('accepts assertions in chains, in nested helpers and in loops that generate tests', () => {
    const source = `
      import { expect, test } from '@playwright/test'
      test.describe('group', () => {
        test.beforeEach(async ({ page }) => { await page.goto('/') })
        for (const theme of ['dark', 'light']) {
          test(theme, async ({ page }) => {
            const check = async () => { await expect.poll(() => page.title()).not.toBe('') }
            await check()
          })
        }
        test('soft', async ({ page }) => { expect(await page.title()).toBe('x') })
      })
    `
    expect(findTestsWithoutAssertions(source)).toEqual([])
  })

  it('does not count a hook as a test or an unrelated function called expectSomething', () => {
    const source = `
      test.beforeEach(async () => {})
      test('named helper only', async () => { expectNothing() })
    `
    expect(findTestsWithoutAssertions(source)).toEqual([{ title: 'named helper only', line: 3 }])
  })

  it('requires a matcher: a bare expect(...) asserts nothing', () => {
    const source = `test('bare', async ({ page }) => { expect(page.getByText('x')) })`
    expect(findTestsWithoutAssertions(source)).toEqual([{ title: 'bare', line: 1 }])
  })

  it('does not count an assertion inside a helper that is never called', () => {
    const source = `test('dead helper', async ({ page }) => {
      const unused = async () => { await expect(page).toHaveTitle('x') }
      await page.goto('/')
    })`
    expect(findTestsWithoutAssertions(source)).toEqual([{ title: 'dead helper', line: 1 }])
  })

  it('follows aliases and extended fixtures of the imported test binding', () => {
    const source = [
      "import { test as base, expect } from '@playwright/test'",
      'const it = base',
      'const test2 = it.extend({})',
      "it('alias', async () => {})",
      "test2('fixture', async () => {})",
      "base('original', async ({ page }) => { await expect(page).toHaveURL('/') })",
    ].join('\n')
    expect(findTestsWithoutAssertions(source)).toEqual([
      { title: 'alias', line: 4 },
      { title: 'fixture', line: 5 },
    ])
  })

  it('accepts assertions in callbacks such as test.step', () => {
    const source = `test('steps', async ({ page }) => {
      await test.step('open', async () => { await expect(page).toHaveURL('/') })
    })`
    expect(findTestsWithoutAssertions(source)).toEqual([])
  })

  // Playwright runs tests written in these spellings; the check cannot follow them, so it reports each one.
  it('reports every spelling of the test API it cannot follow in a spec file', () => {
    const source = [
      "import * as pw from '@playwright/test'",
      "import { test as it, expect } from './fixtures'",
      'const { test: t } = pw',
      'const expect2 = 1',
      'function expect() { return { ok: () => true } }',
      "pw.test('ns', async () => {})",
    ].join('\n')
    expect(findImportProblems(source)).toEqual([
      { line: 1, problem: 'import test/expect by name, not as "pw"' },
      { line: 2, problem: 'do not rename test to it' },
      { line: 2, problem: "import expect from '@playwright/test' only" },
      { line: 3, problem: 'do not destructure pw' },
      { line: 5, problem: 'expect must be the imported one' },
    ])
  })

  it('accepts test from Playwright or a local fixtures module, with expect from Playwright', () => {
    const source = [
      "import { expect, test } from '@playwright/test'",
      "import { test as fixtureTest } from 'some-other-library'",
      "import { gotoHome } from './support'",
      "test('a', async () => { await expect(1).toBe(1) })",
      "test.describe('g', () => { test.beforeEach(async () => {}) })",
      "test.describe.serial('s', () => {})",
      "test('b', async () => { await test.step('x', async () => {}) })",
    ].join('\n')
    expect(findImportProblems(source)).toEqual([])
    expect(findImportProblems("import { expect } from '@playwright/test'\nimport { test } from './fixtures'")).toEqual(
      [],
    )
  })

  it('reports every other use of test', () => {
    const source = [
      "import { test } from './fixtures'",
      "test.extend({})('hidden', async () => {})",
      "test.call(undefined, 'a', async () => {})",
      "(0, test)('a', async () => {})",
      'const it = test',
    ].join('\n')
    expect(findImportProblems(source).map((problem) => problem.line)).toEqual([2, 3, 4, 5])
  })

  it('rejects a fixtures module that exports its own expect', () => {
    expect(
      findFixtureProblems(
        "export { test } from '@playwright/test'\nexport const expect = (v: unknown) => ({ toBeVisible: async () => v })",
      ),
    ).toEqual([{ line: 2, problem: "fixtures must not export expect; specs import it from '@playwright/test'" }])
    expect(findFixtureProblems("export { expect } from '@playwright/test'")).toHaveLength(1)
    expect(
      findFixtureProblems("import { test as base } from '@playwright/test'\nexport const test = base.extend({})"),
    ).toEqual([])
  })

  // Ordinary Playwright APIs that a fail-closed check must still accept.
  it('accepts test.setTimeout and assertions through an expect configured from expect', () => {
    const source = [
      "import { expect, test } from '@playwright/test'",
      'test.setTimeout(60_000)',
      'const slow = expect.configure({ timeout: 10_000 })',
      "test('slow', async ({ page }) => { await slow(page).toHaveTitle('CryptoGuard') })",
    ].join('\n')
    expect(findImportProblems(source)).toEqual([])
    expect(findTestsWithoutAssertions(source)).toEqual([])
  })

  it('counts tests so files outside the spec pattern can be rejected', () => {
    expect(countTests("import { test } from '@playwright/test'\ntest('a', async () => {})")).toBe(1)
    expect(countTests('export const helper = 1')).toBe(0)
  })
})

describe('unguardedTestProblems', () => {
  it('finds every way of importing Playwright’s own test, and nothing else', () => {
    const source = [
      "import { expect, test } from '@playwright/test'",
      "import * as pw from '@playwright/test'",
      "import base from '@playwright/test'",
      "import { test as raw } from '@playwright/test'",
      "import { type Page, expect as check } from '@playwright/test'",
      "import { test as guarded } from './fixtures'",
    ].join('\n')
    expect(unguardedTestProblems(source)).toEqual([1, 2, 3, 4])
    const reexports = [
      "export { test } from '@playwright/test'",
      "export * from '@playwright/test'",
      "export { expect } from '@playwright/test'",
    ].join('\n')
    expect(unguardedTestProblems(reexports)).toEqual([1, 2])
    const override =
      'export const t = test.extend({ resultGuard: [async ({}, use) => { await use(undefined) }, { auto: true }] })'
    expect(unguardedTestProblems(override)).toEqual([1])
    expect(unguardedTestProblems("test.use({ 'resultGuard': undefined })")).toEqual([1])
    expect(unguardedTestProblems('export const A = () => <p />', 'tests/support/a.tsx')).toEqual([])
  })
})
