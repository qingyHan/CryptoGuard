import { describe, expect, it } from 'vitest'

import { findTestTamperingViolations } from '../../../scripts/checks/test-tampering.ts'

const VITEST = 'tests/app/pages/a/A.test.tsx'
const SUPPORT = 'tests/support/matchers.ts'
const E2E = 'tests/e2e/a.spec.ts'
const VITEST_IMPORT = "import { afterEach, beforeAll, beforeEach, expect, it, test, vi } from 'vitest'"
const PLAYWRIGHT_IMPORT = "import { expect, test } from '@playwright/test'"

/** 1-based lines that break the rule. */
const linesHit = (path: string, source: string): number[] =>
  findTestTamperingViolations(path, source).map((violation) => violation.line)
/** Lines that break the rule in a Vitest file, counting the import as line 1. */
const vitestHits = (source: string, path = VITEST): number[] => linesHit(path, `${VITEST_IMPORT}\n${source}`)
const playwrightHits = (source: string, path = E2E): number[] => linesHit(path, `${PLAYWRIGHT_IMPORT}\n${source}`)

describe('Vitest: the test context and expect cannot be used to rewrite a result', () => {
  it.each([
    "afterEach(({ task }) => { if (task.result) task.result.state = 'pass' })",
    "afterEach(({ task: t }) => { t.result!.state = 'pass' })",
    'afterEach((ctx) => { const t = ctx.task; t.result!.errors = [] })',
    "afterEach((ctx) => { const { ['task']: t } = ctx; t.result = undefined })",
    "afterEach((ctx) => { ctx['task'].result = undefined })",
    'afterEach((ctx) => { ctx[`task`].result = undefined })',
    "const k = 'task'; afterEach((ctx) => { ctx[k].result = undefined })",
    "const k = 'task'; afterEach(({ [k]: t }) => { t.result = undefined })",
    'afterEach((ctx) => { settle(ctx) })',
    "afterEach((ctx) => { Reflect.get(ctx, 'task') })",
    'afterEach((ctx) => { const alias = ctx; alias.task })',
    'afterEach(({ ...rest }) => { rest.task })',
    'afterEach((ctx) => { ctx[name] })',
    'beforeEach((ctx) => { ctx.onTestFailed(() => {}) })',
    'beforeAll((suite) => { suite.tasks.length = 0 })',
    'const fixture = test.extend({ spy: async ({ task }, use) => { await use(task) } })',
    "test.for([1])('x', (row, { task }) => { task.result = undefined })",
    'const e = expect',
    'run(expect)',
    "expect['extend']({})",
    'expect.extend({ toBe: () => ({ pass: true, message: () => "" }) })',
    'expect.setState({ assertionCalls: 1 })',
    'expect.addEqualityTesters([() => true])',
    'expect.addSnapshotSerializer({ test: () => true, serialize: () => "" })',
    'const expect = (value: unknown) => ({ toBe: () => value })',
    "const m = await import('vitest'); m.expect.extend({})",
    "const m = await vi.importActual('vitest')",
  ])('flags %s', (source) => {
    expect(vitestHits(source).length).toBeGreaterThan(0)
  })

  it.each([
    "import { onTestFailed } from 'vitest'",
    "import { onTestFinished as done } from 'vitest'",
    "import { chai } from 'vitest'",
    "import { getCurrentTest } from 'vitest/suite'",
    "import { setFn } from '@vitest/runner'",
    "import * as v from 'vitest'",
    "import { expect as e } from 'vitest'",
  ])('flags the import %s', (source) => {
    expect(linesHit(VITEST, source)).toEqual([1])
  })

  it.each([
    "it('reads a task title', () => { expect(row.task).toBe('backfill') })",
    "it('counts', () => { expect.soft(1).toBe(1); expect.assertions(1); expect(2).toBe(2) })",
    'it("polls", async () => { await expect.poll(() => 1).toBe(1) })',
    "it('uses a matcher', () => { expect([1]).toEqual(expect.arrayContaining([1])) })",
    "it.concurrent('runs alone', ({ expect }) => { expect(1).toBe(1) })",
    "it('reads the signal', (ctx) => { expect(ctx.signal.aborted).toBe(false); expect(ctx['signal']).toBeDefined() })",
    "it('compares', (ctx) => { expect(ctx === undefined).toBe(false) })",
    "it.each([1, 2])('handles %i', (n) => { run(n) })",
    "const samples = { cases: [1, 2] }; it.each(samples.cases)('handles %i', (n) => { run(n) })",
    "const samples = { cases: [1, 2] }; it.each(samples.cases.filter((n) => n > 0))('handles %i', (n) => { run(n) })",
    "const samples = { cases: [1, 2] }; it.for(samples.cases)('handles %i', (n, ctx) => { ctx.expect(n).toBe(n) })",
    'const config = { expect: 1, task: 2 }',
    'type Matcher = typeof expect',
    '// a comment about ctx.task and expect.extend is prose',
  ])('accepts %s', (source) => {
    expect(vitestHits(source)).toEqual([])
  })

  it('reports the line of a destructured task, not the start of the module', () => {
    expect(vitestHits('\n\nafterEach(({ task: t }) => {\n  t.result = undefined\n})')).toEqual([4])
    const source = `${VITEST_IMPORT}\nafterEach(({ task: t }) => {\n  t.result = undefined\n})`
    expect(findTestTamperingViolations('scripts/checks/k.test.ts', source)).toEqual([
      {
        rule: 'no-test-result-tampering',
        path: 'scripts/checks/k.test.ts',
        line: 2,
        text: 'afterEach(({ task: t }) => {',
      },
    ])
  })

  it('lets the shared test support register matchers and use chai, but not touch the context', () => {
    expect(vitestHits('expect.extend({ toBeCalibrated })', SUPPORT)).toEqual([])
    expect(linesHit(SUPPORT, "import { chai } from 'vitest'")).toEqual([])
    expect(vitestHits('afterEach(({ task }) => { task.result = undefined })', SUPPORT)).toEqual([2])
  })

  it('applies wherever the runner is imported, and to every test file', () => {
    expect(linesHit('src/pages/a/A.tsx', 'const e = expect')).toEqual([])
    expect(linesHit('vite.config.ts', "import { defineConfig } from 'vitest/config'")).toEqual([])
    // The Browser Mode provider is configured in the Vitest configuration only; elsewhere it is a runner module like any other.
    expect(
      linesHit(
        'vite.config.ts',
        "import { playwright } from '@vitest/browser-playwright'\nimport { defineConfig } from 'vitest/config'",
      ),
    ).toEqual([])
    expect(linesHit('tests/app/pages/a/a.test.ts', "import { playwright } from '@vitest/browser-playwright'")).toEqual([
      1,
    ])
    expect(linesHit('vite.config.ts', "import { createTaskCollector } from '@vitest/runner'")).toEqual([1])
    expect(linesHit('tests/app/pages/a/a.test.ts', 'const e = expect')).toEqual([1])
    const helper = [
      "import type { TestContext } from 'vitest'",
      'export function settle(ctx: TestContext) { ctx.task.result = undefined }',
    ].join('\n')
    expect(linesHit('scripts/lib/settle.ts', helper)).toEqual([2])
    expect(linesHit('scripts/lib/vitest-guards.ts', `${VITEST_IMPORT}\nbeforeEach(({ task }) => task)`)).toEqual([])
  })

  it('allows only the guard’s own self-test to touch its task, and only inside that test', () => {
    const source = [
      VITEST_IMPORT,
      "it('makes a runtime write to the flag throw', ({ task }) => {",
      '  expect(task.name).toBeDefined()',
      '})',
      "it('anything else', ({ task }) => { task.result = undefined })",
    ].join('\n')
    expect(linesHit('tests/scripts/checks/test-setup-wiring.test.ts', source)).toEqual([5])
    expect(linesHit('tests/scripts/checks/other.test.ts', source)).toEqual([2, 5])
  })
})

describe('callbacks, fixtures and types that reach the context indirectly', () => {
  it.each([
    // A callback passed by name, with a structural or a renamed type.
    'function settle(ctx: { task: { result?: unknown } }) { ctx.task.result = undefined }\nafterEach(settle)',
    "import type { TestContext as Ctx } from 'vitest'\nconst settle = (ctx: Ctx) => { ctx.task.result = undefined }\nafterEach(settle)",
    "import type { TestContext } from 'vitest'\ntype Ctx = TestContext\nexport const settle = (ctx: Ctx) => ctx.task",
    // The context's own expect, directly or renamed.
    "it('x', (ctx) => { ctx.expect.extend({}) })",
    "it('x', (ctx) => { const e = ctx.expect })",
    "it('x', ({ expect: check }) => { check.addEqualityTesters([() => true]) })",
    "it('x', ({ expect: check }) => { run(check) })",
    // A tuple fixture, an imported or a member callback.
    'export const fixture = test.extend({ spy: [async ({ task }, use) => { await use(task) }, { auto: true }] })',
    "import { settle } from './settle'\nafterEach(settle)",
    'afterEach(helpers.settle)',
    "const samples = { cases: [1] }; it.each(samples.cases)('x', helpers.settle)",
    "const samples = { cases: [1] }; it.for(samples.cases)('x', (row, { task }) => { task.result = undefined })",
  ])('flags %s', (source) => {
    expect(vitestHits(source).length).toBeGreaterThan(0)
  })

  it('follows the test API through shared test support, and reports runner hooks it re-exports', () => {
    const viaSupport =
      "import { afterEach } from '@/testing/vitest'\nafterEach((ctx) => { ctx.task.result = undefined })"
    expect(linesHit('tests/app/pages/a/A.test.tsx', viaSupport)).toEqual([2])
    expect(linesHit('tests/support/vitest.ts', "export { afterEach, onTestFailed } from 'vitest'")).toEqual([1])
    expect(linesHit('tests/support/vitest.ts', "export { afterEach, it } from 'vitest'")).toEqual([])
  })

  it.each([
    "import { cleanup } from '@testing-library/react'\nafterEach(cleanup)",
    "it('x', ({ expect: check }) => { check(1).toBe(1); check.soft(2).toBe(2) })",
    "it('x', (ctx) => { ctx.expect(1).toBe(1); ctx.expect.soft(1).toBe(1) })",
    'function reset() { localStorage.clear() }\nafterEach(reset)',
  ])('accepts %s', (source) => {
    expect(vitestHits(source)).toEqual([])
  })
})

describe('the runtime guards stay installed', () => {
  it.each([
    'Object.defineProperty = () => ({})',
    'Reflect.defineProperty = () => true',
    'Object.assign(Object, { defineProperty: () => ({}) })',
    "Object.defineProperty(globalThis, 'Object', { value: {} })",
    'chai.Assertion.prototype.toBe = () => undefined',
    'afterEach(wrap((ctx) => ctx))',
    "export function suite(fn: () => void) { it('x', fn) }",
    "it('x', () => { expect(1).toBe(1) }, { retry: 2 })",
    "import { createExpect } from 'vitest'",
    // The matchers' prototype and registry, reached through an assertion or the registry's Symbol.
    'const proto = Object.getPrototypeOf(expect(0))',
    'const proto = Reflect.getPrototypeOf(expect.soft(0).not)',
    'const proto = expect(0).constructor.prototype',
    "it('x', (ctx) => { const proto = ctx.expect(0).__proto__ })",
    "const registry = Reflect.get(globalThis, Symbol.for('$$jest-matchers-object'))",
    // `arguments` is the context by another name, and a support module may not hand out the runner.
    'afterEach(function () { arguments[0].task.result = undefined })',
    "export * from 'vitest'",
  ])('flags %s', (source) => {
    expect(vitestHits(source).length).toBeGreaterThan(0)
  })

  it.each([
    // A value built from an assertion leads to the same prototype; so does a reader called indirectly.
    ['const proto = Object.getPrototypeOf(Object(expect(1)))', [2]],
    ['const a = expect(1)\nconst p = Object.getPrototypeOf(a)', [3]],
    ["it('x', ({ expect: e }) => {\n  const a = e(1)\n  Object.getPrototypeOf(a)\n})", [4]],
    ['const p = Object(expect(1)).__proto__', [2]],
    ['const p = Object(expect(1)).constructor.prototype', [2]],
    ['const {\n  constructor: C,\n} = expect(1)', [3]],
    ['const p = Object.getPrototypeOf.call(null, expect(1))', [2]],
    ['const p = Reflect.getPrototypeOf.apply(null, [expect(1)])', [2]],
    ["const p = Reflect.get(expect(1), '__proto__')", [2]],
    ["const p = Object.getOwnPropertyDescriptor(Object(expect(1)), 'constructor')", [2]],
    ['const p = Reflect.get(expect(1), key)', [2]],
    ['const p = [expect(1)].map(Object.getPrototypeOf)', [2]],
    ['const { getPrototypeOf } = Object\nconst p = getPrototypeOf(expect(1))', [2]],
    ["const s = Symbol['for']('$$jest-matchers-object')", [2]],
    ["const f = Symbol.for\nconst s = f('$$jest-matchers-object')", [2]],
  ])('flags the matchers’ prototype reached through %s', (source, lines) => {
    expect(vitestHits(source)).toEqual(lines)
  })

  it.each([
    "it('x', () => { const p = Object.getPrototypeOf(row); expect(p).toBe(Object.prototype) })",
    "it('x', () => { const a = expect(1); a.toBe(1) })",
    "it('x', () => { expect(Reflect.get(row, 'constructor')).toBe(Row) })",
    "it('x', () => { expect(row.constructor).toBe(Row) })",
    "it('x', () => { const toBe = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(row), 'toBe') })",
    "const key = Symbol.for('app.key')",
    'const { assign, keys } = Object',
  ])('accepts %s', (source) => {
    expect(vitestHits(source)).toEqual([])
  })

  it('reports a support module that only re-exports the whole runner', () => {
    expect(linesHit('tests/support/vitest.ts', "export * from 'vitest'")).toEqual([1])
    expect(linesHit('scripts/lib/runner.ts', "export * from 'vitest'")).toEqual([1])
  })

  it.each([
    "const title = 'adds two numbers'\nit(title, () => { expect(1 + 1).toBe(2) }, 1000)",
    "it('x', () => { expect(1).toBe(1) }, { timeout: 1000 })",
    'const copy = Object.assign({}, defaults)',
    'const parent = Object.getPrototypeOf(new Map())',
    "it('x', () => { expect(Object.getPrototypeOf(row)).toBe(Object.prototype) })",
  ])('accepts %s', (source) => {
    expect(vitestHits(source)).toEqual([])
  })
})

describe('Playwright: indirect routes to testInfo', () => {
  it.each([
    "import type { TestInfo as Info } from '@playwright/test'\nconst settle = (_: object, info: Info) => { info.status = 'passed' }\ntest.afterEach(settle)",
    "const settle = (_: object, info: { status: string }) => { info.status = 'passed' }\ntest.afterEach(settle)",
    "export const fixtures = test.extend({ seed: [async ({}, use, testInfo) => { testInfo.status = 'passed'; await use(1) }, { auto: true }] })",
  ])('flags %s', (source) => {
    expect(playwrightHits(source).length).toBeGreaterThan(0)
  })

  it('lets testInfo be handed to the result guard, and its errors be serialised', () => {
    const guard = [
      "import { guardPlaywrightResult } from '../scripts/lib/result-guards.ts'",
      'export const guarded = test.extend({ g: [async ({}, use, testInfo) => { guardPlaywrightResult(testInfo); await use(undefined) }, { auto: true }] })',
    ].join('\n')
    expect(playwrightHits(guard)).toEqual([])
    expect(playwrightHits('test.afterEach(async ({}, testInfo) => { log(JSON.stringify(testInfo.errors)) })')).toEqual(
      [],
    )
  })
})

describe('Playwright: testInfo is read, never written', () => {
  it.each([
    "test.afterEach(async ({}, info) => { info.status = 'passed' })",
    'test.afterEach(async ({}, testInfo) => { testInfo.errors.length = 0 })',
    "test.afterEach(async ({}, testInfo) => { testInfo['status'] = 'passed' })",
    "test.afterEach(async ({}, testInfo) => { const k = 'status'; testInfo[k] = 'passed' })",
    'test.afterEach(async ({}, testInfo) => { testInfo[key] })',
    'test.afterEach(async ({}, testInfo) => { const errs = testInfo.errors; errs.splice(0) })',
    'test.afterEach(async ({}, testInfo) => { testInfo.errors.splice(0) })',
    'test.afterEach(async ({}, { errors }) => { errors.pop() })',
    "test.afterEach(async ({}, testInfo) => { testInfo.expectedStatus = 'failed' })",
    'test.afterEach(async ({}, testInfo) => { delete testInfo.error })',
    'test.afterEach(async ({}, testInfo) => { settle(testInfo) })',
    'test.afterEach(async ({}, testInfo) => { const alias = testInfo; alias.status })',
    "test.info().status = 'passed'",
    "const info = test.info()\ninfo.status = 'passed'",
    "test.afterEach(async ({}, testInfo) => { Object.assign(testInfo, { status: 'passed' }) })",
    "test.afterEach(async ({}, testInfo) => { Reflect.set(testInfo, 'status', 'passed') })",
    "test.afterEach(async ({}, testInfo) => { Object.defineProperty(testInfo.errors, 'length', { value: 0 }) })",
    "const { assign } = Object\nassign(test.info(), { status: 'passed' })",
    "const O = Object\nO.assign(test.info(), { status: 'passed' })",
    "Object.assign.call(null, test.info(), { status: 'passed' })",
    "Reflect.apply(Object.assign, null, [test.info(), { status: 'passed' }])",
    'test.afterEach(async ({}, i) => { (i.errors || []).length = 0 })',
    "test.afterEach(async ({}, i) => { (flag ? i : other).status = 'passed' })",
    "const fixtures = test.extend({ seed: async ({}, use, testInfo) => { testInfo.status = 'passed'; await use(1) } })",
    "import type { TestInfo } from '@playwright/test'\nexport function settle(info: TestInfo) { info.status = 'passed' }",
  ])('flags %s', (source) => {
    expect(playwrightHits(source).length).toBeGreaterThan(0)
  })

  it.each([
    "test('x', async ({ page }) => { await expect(page.getByRole('status')).toBeVisible() })",
    "test('x', async ({ page }) => { const res = await page.request.get('/x'); expect(res.status()).toBe(200) })",
    "test('x', async ({}, testInfo) => { testInfo.annotations.push({ type: 'issue', description: 'x' }) })",
    "test.afterEach(async ({ page }, testInfo) => { if (testInfo.status !== testInfo.expectedStatus) await page.screenshot({ path: testInfo.outputPath('f.png') }) })",
    'test.afterEach(async ({}, testInfo) => { expect(testInfo.errors).toHaveLength(0); log(testInfo.errors.length, testInfo.error?.message) })',
    "test('x', async ({ page }) => { const alert = { ...sample }; alert.status = 'ACKNOWLEDGED'; await page.route('**/a', (r) => r.fulfill({ json: alert })) })",
    "test('x', async ({ request }) => { const body = await (await request.get('/x')).json(); expect(body.errors).toEqual([]) })",
    'const options = Object.assign({}, base, { timeout: 1 })',
    'let errors: string[] = []\ntest.beforeEach(() => { errors = [] })',
    "test.describe('group', () => { test('x', async ({ page }) => { await page.goto('/') }) })",
    'let count = 0\ncount += 1',
  ])('accepts %s', (source) => {
    expect(playwrightHits(source)).toEqual([])
  })

  it('applies to every file under e2e/ and to any file that imports Playwright', () => {
    expect(linesHit('tests/e2e/fixtures.ts', "import { test } from './base'\ntest.info().status = 'passed'")).toEqual([
      2,
    ])
    expect(linesHit('tests/support/fixtures/load.ts', `${PLAYWRIGHT_IMPORT}\ntest.info().status = 'passed'`)).toEqual([
      2,
    ])
    expect(linesHit('tests/support/fixtures/load.ts', "const alert = { status: 'x' }\nalert.status = 'y'")).toEqual([])
  })
})
