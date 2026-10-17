/**
 * The unhandled-request guard only works if the component-test setup calls it after every test.
 * B0-审查-2 建议-1 showed that deleting that call left every test green, so the wiring itself is
 * locked here: the app project must load src/testing/setup.ts, and that file must call the guard
 * inside afterEach.
 */
import { describe, expect, it } from 'vitest'

import { callArguments, identifierName, isNode, nodeType, parseSource, walk, type Node } from '../lib/ast.ts'
import { readProjectFile } from '../lib/files.ts'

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

describe('component-test setup wiring', () => {
  const setup = parseSource(readProjectFile('src/testing/setup.ts')).body

  it('runs the unhandled-request guard after every test', () => {
    const afterEachCallbacks = callsIn(setup)
      .filter((call) => calleeName(call) === 'afterEach')
      .flatMap((call) => callArguments(call))
    expect(callsIn(afterEachCallbacks).map(calleeName)).toContain('unhandledRequests.assertNoneSince')
  })

  it('makes MSW reject unhandled requests as well', () => {
    expect(readProjectFile('src/testing/setup.ts')).toMatch(/server\.listen\(\{\s*onUnhandledFrame:\s*'error'\s*\}\)/)
  })

  it('loads the expected-failure guard in both projects and the MSW setup in the app (jsdom) project', () => {
    const config = readProjectFile('vite.config.ts')
    expect(config).toMatch(
      /setupFiles:\s*\[\s*'\.\/scripts\/lib\/vitest-guards\.ts',\s*'\.\/src\/testing\/setup\.ts'\s*\]/,
    )
    expect(config.match(/'\.\/scripts\/lib\/vitest-guards\.ts'/g)).toHaveLength(2)
  })

  // B0-审查-4 应修-2: a test could flip itself into an expected failure at run time.
  it('freezes each test’s expected-failure flag before it runs', () => {
    const guard = parseSource(readProjectFile('scripts/lib/vitest-guards.ts')).body
    const beforeEachCallbacks = callsIn(guard)
      .filter((call) => calleeName(call) === 'beforeEach')
      .flatMap((call) => callArguments(call))
    expect(callsIn(beforeEachCallbacks).map(calleeName)).toContain('Object.defineProperty')
  })

  it('makes a runtime write to the flag throw', ({ task }) => {
    expect(() => Object.assign(task, { fails: true })).toThrow(/read only property 'fails'/)
  })
})
