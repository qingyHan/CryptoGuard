/**
 * The test guards only work while they are wired in: deleting the unhandled-request check from the
 * component-test setup, a setup file from vite.config.ts, or the auto fixture from tests/e2e/fixtures.ts
 * would leave every test green. The wiring itself is therefore locked here, and the guards are shown
 * to act on the real runner's objects.
 */
import { describe, expect, it } from 'vitest'

import {
  callArguments,
  identifierName,
  isNode,
  nodeType,
  parseSource,
  walk,
  type Node,
} from '../../../scripts/lib/ast.ts'
import { readProjectFile } from '../../../scripts/lib/files.ts'

/** Every call expression within `scope`. */
function callsIn(scope: unknown): Node[] {
  const found: Node[] = []
  walk(scope, (node) => {
    if (nodeType(node) === 'CallExpression') found.push(node)
  })
  return found
}

/** `object.method(...)` → "object.method"; `fn(...)` → "fn". */
function calleeName(call: Node): string {
  const callee = call['callee']
  if (nodeType(callee) === 'MemberExpression' && isNode(callee)) {
    return `${identifierName(callee['object']) ?? '?'}.${identifierName(callee['property']) ?? '?'}`
  }
  return identifierName(callee) ?? '?'
}

/** The names called inside the callbacks given to calls named `name` in `file`. */
const calledInside = (file: string, name: string): string[] =>
  callsIn(
    callsIn(parseSource(readProjectFile(file)).body)
      .filter((call) => calleeName(call) === name)
      .flatMap((call) => callArguments(call)),
  ).map(calleeName)

describe('test guard wiring', () => {
  it('runs the unhandled-request guard after every component test', () => {
    expect(calledInside('tests/support/setup.ts', 'afterEach')).toContain('unhandledRequests.assertNoneSince')
  })

  it('makes MSW reject unhandled requests as well', () => {
    expect(readProjectFile('tests/support/setup.ts')).toMatch(/server\.listen\(\{\s*onUnhandledFrame:\s*'error'\s*\}\)/)
  })

  it('loads the result guards first and the matcher guard last in every project', () => {
    const config = readProjectFile('vite.config.ts')
    const guards = "'\\./scripts/lib/vitest-guards\\.ts'"
    const freeze = "'\\./scripts/lib/vitest-matchers-guard\\.ts'"
    // The app project: the result guard, the commit watcher (it must load before react-dom), the shared
    // setup, the matcher guard; a comment may stand before an entry.
    expect(config).toMatch(
      new RegExp(
        String.raw`setupFiles:\s*\[\s*${guards},\s*(?://[^\n]*\s*)*'\./tests/support/react-commits\.ts',\s*'\./tests/support/setup\.ts',\s*${freeze},?\s*\]`,
      ),
    )
    // The browser and the scripts projects: the two guards alone.
    expect(config.match(new RegExp(String.raw`setupFiles:\s*\[\s*${guards},\s*${freeze},?\s*\]`, 'g'))).toHaveLength(2)
    expect(config.match(/setupFiles:/g)).toHaveLength(3)
  })

  // The result guard refuses to rerun a failed test, so retries are not configured anywhere.
  it('configures no retries', () => {
    expect(readProjectFile('vite.config.ts')).not.toMatch(/\bretry\s*:/)
    expect(readProjectFile('package.json')).not.toMatch(/--retry/)
  })

  it('freezes each test’s expected-failure flag and guards its result before it runs', () => {
    expect(calledInside('scripts/lib/vitest-guards.ts', 'beforeEach')).toEqual(
      expect.arrayContaining(['defineProperty', 'guardVitestResult']),
    )
  })

  it('checks the matchers and equality testers before and after every test', () => {
    const file = 'scripts/lib/vitest-matchers-guard.ts'
    const calls = callsIn(parseSource(readProjectFile(file)).body).map(calleeName)
    expect(calls).toContain('matcherGuard')
    expect(calledInside(file, 'beforeEach')).toContain('verify')
    expect(calledInside(file, 'afterEach')).toContain('verify')
    expect(calls).toEqual(expect.arrayContaining(['Object.defineProperty', 'Object.freeze', 'createExpect']))
  })

  it('guards every Playwright test through an auto fixture', () => {
    const source = readProjectFile('tests/e2e/fixtures.ts')
    expect(calledInside('tests/e2e/fixtures.ts', 'base.extend')).toContain('guardPlaywrightResult')
    expect(source).toMatch(/\{\s*auto:\s*true\s*\}/)
  })

  it('makes a runtime write to the flag throw', ({ task }) => {
    expect(() => Object.assign(task, { fails: true })).toThrow(/read only property 'fails'/)
    expect(Object.getOwnPropertyDescriptor(task, 'result')?.configurable).toBe(false)
    expect(Object.getOwnPropertyDescriptor(task.result ?? {}, 'state')?.configurable).toBe(false)
    // The matchers are locked, so replacing one throws at once rather than at the next comparison.
    const matchers: unknown = Object.getPrototypeOf(expect(0))
    const toBe =
      typeof matchers === 'object' && matchers !== null ? Object.getOwnPropertyDescriptor(matchers, 'toBe') : undefined
    expect(toBe).toMatchObject({ writable: false, configurable: false })
  })

  // The matcher guard compares rather than freezes, because Vitest registers matchers again for every
  // test's own expect.
  it.concurrent('lets a concurrent test assert with its own expect', ({ expect: local }) => {
    local(1 + 1).toBe(2)
    local([1, 2]).toEqual(local.arrayContaining([2]))
    expect(local.getState().assertionCalls).toBe(2)
  })
})
