/**
 * Playwright tests are outside Oxlint's expect-expect rule (it only recognises Jest/Vitest), so a
 * test that merely navigates would pass silently. This parses each spec with SWC and requires
 * every test() body to make an assertion: an `expect(...)` call followed by a matcher call, e.g.
 * `await expect(page).toHaveTitle(...)`. A bare `expect(x)` asserts nothing and does not count.
 *
 * What counts as reaching an assertion: code in the test callback, callbacks passed to calls inside
 * it (test.step, loops over Promise.all, ...), and local helper functions that the test calls.
 * A helper that is defined but never called does not count. Helpers imported from other modules
 * are not followed: keep at least one assertion visible in the test itself.
 *
 * Tests are recognised through the `test` binding imported from @playwright/test, its aliases
 * (`const it = test`) and fixtures derived from it (`const test = base.extend(...)`).
 */
import {
  FUNCTION_TYPES,
  callArguments,
  identifierName,
  isNode,
  nodeType,
  parseSource,
  stringValue,
  walk,
  type Node,
} from '../lib/ast.ts'

export interface MissingAssertion {
  title: string
  line: number
}

export interface ImportProblem {
  line: number
  problem: string
}

const PLAYWRIGHT = '@playwright/test'
/** The auto fixture in tests/e2e/fixtures.ts that guards each test's result. */
const RESULT_GUARD = 'resultGuard'
const TEST_API = new Set(['test', 'expect'])
const isTestApiSource = (source: unknown): boolean =>
  typeof source === 'string' && (source === PLAYWRIGHT || source.startsWith('./') || source.startsWith('../'))

/**
 * Spec files reach the test API in one spelling only: `import { test, expect } from
 * '@playwright/test'` or from a local fixtures module, without renaming. A namespace import
 * (`pw.test(...)`), a renamed import, destructuring or a home-made `expect` would let tests or
 * assertions go unrecognised, so each is reported rather than guessed at.
 */
export function findImportProblems(source: string): ImportProblem[] {
  const { body, lineOf } = parseSource(source)
  const problems: ImportProblem[] = []
  const imported = new Set<string>()
  /** Local names bound to the imported `test` (renaming is reported separately). */
  const testLocals = new Set<string>()
  const namespaces = new Set<string>()
  for (const statement of body) {
    if (nodeType(statement) !== 'ImportDeclaration') continue
    const from = isNode(statement['source']) ? statement['source']['value'] : undefined
    if (!isTestApiSource(from)) continue
    const specifiers = statement['specifiers']
    for (const specifier of Array.isArray(specifiers) ? specifiers.filter(isNode) : []) {
      const local = identifierName(specifier['local'])
      if (nodeType(specifier) === 'ImportNamespaceSpecifier' || nodeType(specifier) === 'ImportDefaultSpecifier') {
        if (local !== undefined) namespaces.add(local)
        problems.push({ line: lineOf(specifier), problem: `import test/expect by name, not as "${local ?? '?'}"` })
        continue
      }
      const name = identifierName(specifier['imported']) ?? local
      if (name !== undefined && TEST_API.has(name)) {
        imported.add(name)
        if (name === 'test' && local !== undefined) testLocals.add(local)
        if (local !== name)
          problems.push({ line: lineOf(specifier), problem: `do not rename ${name} to ${local ?? '?'}` })
        // A fixtures module may provide `test`, but `expect` is Playwright's own: a home-made one could pass anything.
        if (name === 'expect' && from !== PLAYWRIGHT) {
          problems.push({ line: lineOf(specifier), problem: "import expect from '@playwright/test' only" })
        }
      }
    }
  }
  // Every use of `test` must be a recognisable form; anything else (`test.extend({})(…)`,
  // `test.call(…)`, `(0, test)(…)`, `const it = test`) could declare tests the check cannot see.
  const visit = (value: unknown, parent: Node | undefined, key: string): void => {
    if (Array.isArray(value)) {
      for (const item of value) visit(item, parent, key)
      return
    }
    if (!isNode(value)) return
    if (nodeType(value) === 'ImportDeclaration') return
    if (testLocals.has(identifierName(value) ?? '') && !isRecognisedTestUse(parent, key)) {
      problems.push({
        line: lineOf(value),
        problem: 'use test only as test(…) or test.describe/step/before*/after*/use/info(…)',
      })
    }
    for (const [childKey, child] of Object.entries(value)) {
      if (childKey !== 'span') visit(child, value, childKey)
    }
  }
  visit(body, undefined, '')
  walk(body, (node) => {
    const type = nodeType(node)
    if (type === 'VariableDeclarator' && nodeType(node['id']) === 'ObjectPattern') {
      const init = identifierName(node['init'])
      if (init !== undefined && (imported.has(init) || namespaces.has(init))) {
        problems.push({ line: lineOf(node), problem: `do not destructure ${init}` })
      }
    }
    const declared =
      type === 'VariableDeclarator'
        ? identifierName(node['id'])
        : type === 'FunctionDeclaration'
          ? identifierName(node['identifier'])
          : undefined
    if (declared === 'expect') problems.push({ line: lineOf(node), problem: 'expect must be the imported one' })
    return true
  })
  return problems
}

const TEST_MEMBERS = new Set([
  'describe',
  'step',
  'beforeEach',
  'afterEach',
  'beforeAll',
  'afterAll',
  'use',
  'info',
  'setTimeout',
])

/** `test(…)` itself, or `test.<member>` with a known member (further chained: `test.describe.serial(…)`). */
function isRecognisedTestUse(parent: Node | undefined, key: string): boolean {
  if (parent === undefined) return false
  if (nodeType(parent) === 'CallExpression' && key === 'callee') return true
  if (nodeType(parent) === 'MemberExpression' && key === 'object') {
    return TEST_MEMBERS.has(identifierName(parent['property']) ?? '')
  }
  // A property name (`pw.test`) or an object key (`{ test: t }`) is not the binding itself.
  if (nodeType(parent) === 'MemberExpression' && key === 'property') return true
  if (/^(KeyValueProperty|KeyValuePatternProperty)$/.test(nodeType(parent) ?? '') && key === 'key') return true
  // The identifier inside an export or import specifier is a declaration, not a use.
  return nodeType(parent) === 'ExportSpecifier'
}

/** Problems in a non-spec e2e module, such as fixtures: it may provide `test`, never its own `expect`. */
export function findFixtureProblems(source: string): ImportProblem[] {
  const { body, lineOf } = parseSource(source)
  const problems: ImportProblem[] = []
  walk(body, (node) => {
    const type = nodeType(node)
    let exported: string[] = []
    if (type === 'ExportSpecifier') {
      exported = [identifierName(node['exported']) ?? identifierName(node['orig']) ?? '']
    } else if (type === 'ExportDeclaration' && isNode(node['declaration'])) {
      const declaration = node['declaration']
      const declarators = declaration['declarations']
      exported = [
        identifierName(declaration['identifier']) ?? '',
        ...(Array.isArray(declarators) ? declarators.filter(isNode).map((d) => identifierName(d['id']) ?? '') : []),
      ]
    }
    if (exported.includes('expect')) {
      problems.push({
        line: lineOf(node),
        problem: "fixtures must not export expect; specs import it from '@playwright/test'",
      })
    }
    return true
  })
  return problems
}

/** Local names bound to Playwright's `test`: imports, aliases and `.extend()` fixtures. */
function testBindings(body: Node[]): Set<string> {
  const names = new Set<string>(['test'])
  for (const statement of body) {
    if (nodeType(statement) !== 'ImportDeclaration') continue
    const source = statement['source']
    if (!isNode(source) || source['value'] !== PLAYWRIGHT) continue
    const specifiers = statement['specifiers']
    for (const specifier of Array.isArray(specifiers) ? specifiers : []) {
      if (nodeType(specifier) !== 'ImportSpecifier' || !isNode(specifier)) continue
      const imported = identifierName(specifier['imported']) ?? identifierName(specifier['local'])
      const local = identifierName(specifier['local'])
      if (imported === 'test' && local !== undefined) names.add(local)
    }
  }
  // Aliases may chain (`const a = test; const b = a.extend(...)`), so repeat until nothing is added.
  let grew = true
  while (grew) {
    grew = false
    walk(body, (node) => {
      if (nodeType(node) !== 'VariableDeclarator') return
      const id = identifierName(node['id'])
      if (id === undefined || names.has(id)) return
      if (derivesFromTest(node['init'], names)) {
        names.add(id)
        grew = true
      }
    })
  }
  return names
}

function derivesFromTest(init: unknown, names: Set<string>): boolean {
  const direct = identifierName(init)
  if (direct !== undefined) return names.has(direct)
  if (nodeType(init) !== 'CallExpression' || !isNode(init)) return false
  const callee = init['callee']
  if (nodeType(callee) !== 'MemberExpression' || !isNode(callee)) return false
  const object = identifierName(callee['object'])
  return object !== undefined && names.has(object) && identifierName(callee['property']) === 'extend'
}

/** A direct `test(...)` call — not `test.describe(...)` or hooks such as `test.beforeEach(...)`. */
function isTestCall(node: Node, bindings: Set<string>): boolean {
  if (nodeType(node) !== 'CallExpression') return false
  const name = identifierName(node['callee'])
  return name !== undefined && bindings.has(name)
}

/** `expect` and the expects configured from it: `const slow = expect.configure({ timeout: 10_000 })`. */
function expectNames(body: unknown): Set<string> {
  const names = new Set(['expect'])
  walk(body, (node) => {
    if (nodeType(node) !== 'VariableDeclarator') return
    const id = identifierName(node['id'])
    const init = node['init']
    if (id === undefined || nodeType(init) !== 'CallExpression' || !isNode(init)) return
    const callee = init['callee']
    if (
      nodeType(callee) === 'MemberExpression' &&
      isNode(callee) &&
      identifierName(callee['object']) === 'expect' &&
      identifierName(callee['property']) === 'configure'
    ) {
      names.add(id)
    }
  })
  return names
}

/** `expect(x)`, `expect.soft(x)`, `expect.poll(fn)` — the call a matcher hangs off. */
function isExpectCall(node: unknown, expects: ReadonlySet<string>): boolean {
  if (nodeType(node) !== 'CallExpression' || !isNode(node)) return false
  let callee: unknown = node['callee']
  while (nodeType(callee) === 'MemberExpression' && isNode(callee)) callee = callee['object']
  return expects.has(identifierName(callee) ?? '')
}

/** `<expect call>(.not|.resolves|...)*.matcher(...)`. */
function isAssertion(node: Node, expects: ReadonlySet<string>): boolean {
  if (nodeType(node) !== 'CallExpression') return false
  const callee = node['callee']
  if (nodeType(callee) !== 'MemberExpression' || !isNode(callee)) return false
  let object: unknown = callee['object']
  while (nodeType(object) === 'MemberExpression' && isNode(object)) object = object['object']
  return isExpectCall(object, expects)
}

/** Functions bound to a name inside `scope`: `const check = async () => {...}` and `function check() {}`. */
function localFunctions(scope: unknown): Map<string, Node> {
  const functions = new Map<string, Node>()
  walk(scope, (node) => {
    if (nodeType(node) === 'VariableDeclarator') {
      const id = identifierName(node['id'])
      const init = node['init']
      if (id !== undefined && FUNCTION_TYPES.has(nodeType(init) ?? '') && isNode(init)) functions.set(id, init)
    } else if (nodeType(node) === 'FunctionDeclaration') {
      const id = identifierName(node['identifier'])
      if (id !== undefined) functions.set(id, node)
    }
  })
  return functions
}

function reachesAssertion(testCall: Node, expects: ReadonlySet<string>): boolean {
  const helpers = localFunctions(testCall)
  const followed = new Set<Node>()
  const visit = (value: unknown, isCallArgument: boolean): boolean => {
    if (Array.isArray(value)) return value.some((item) => visit(item, false))
    if (!isNode(value)) return false
    const type = nodeType(value)
    // A function literal only runs if something calls it: a call argument (callback) qualifies,
    // a named helper qualifies when the test calls it (handled below); anything else is skipped.
    if (type !== undefined && FUNCTION_TYPES.has(type) && !isCallArgument) return false
    if (type === 'CallExpression') {
      if (isAssertion(value, expects)) return true
      const helper = helpers.get(identifierName(value['callee']) ?? '')
      if (helper !== undefined && !followed.has(helper)) {
        followed.add(helper)
        if (visit(helper, true)) return true
      }
      if (visit(value['callee'], false)) return true
      return callArguments(value).some((argument) => visit(argument, true))
    }
    return Object.entries(value).some(([key, child]) => key !== 'span' && visit(child, false))
  }
  return visit(testCall, false)
}

function titleOf(call: Node): string {
  const [first] = callArguments(call)
  return isNode(first) && typeof first['value'] === 'string' ? first['value'] : '(untitled)'
}

function testCalls(source: string): { calls: Node[]; body: Node[]; lineOf: (node: Node) => number } {
  const { body, lineOf } = parseSource(source)
  const bindings = testBindings(body)
  const calls: Node[] = []
  walk(body, (node) => {
    if (isTestCall(node, bindings)) calls.push(node)
  })
  return { calls, body, lineOf }
}

export function findTestsWithoutAssertions(source: string): MissingAssertion[] {
  const { calls, body, lineOf } = testCalls(source)
  const expects = expectNames(body)
  return calls
    .filter((call) => !reachesAssertion(call, expects))
    .map((call) => ({ title: titleOf(call), line: lineOf(call) }))
}

/**
 * Lines that import or re-export Playwright's own `test`, or override the result guard. Only
 * tests/e2e/fixtures.ts may do either: every other module takes `test` from it, so every test carries the
 * auto fixture that guards its result, and no extension replaces that fixture.
 */
export function unguardedTestProblems(source: string, path = 'source.ts'): number[] {
  const { body, lineOf } = parseSource(source, path)
  const lines = body
    .filter((statement) =>
      /^(ImportDeclaration|ExportNamedDeclaration|ExportAllDeclaration)$/.test(nodeType(statement) ?? ''),
    )
    .filter((statement) => isNode(statement['source']) && statement['source']['value'] === PLAYWRIGHT)
    .flatMap((statement) => {
      if (nodeType(statement) === 'ExportAllDeclaration') return [lineOf(statement)]
      const specifiers = statement['specifiers']
      return (Array.isArray(specifiers) ? specifiers.filter(isNode) : [])
        .filter((specifier) => {
          const type = nodeType(specifier)
          if (type !== 'ImportSpecifier' && type !== 'ExportSpecifier') return true // namespace, default
          const name = identifierName(specifier['imported']) ?? identifierName(specifier['orig'])
          return (name ?? identifierName(specifier['local'])) === 'test'
        })
        .map((specifier) => lineOf(specifier))
    })
  walk(body, (node) => {
    const type = nodeType(node)
    if (type !== 'KeyValueProperty' && type !== 'MethodProperty') return
    const key = node['key']
    const name = identifierName(key) ?? stringValue(key) ?? (isNode(key) ? stringValue(key['expression']) : undefined)
    // SWC gives a key-value property no position of its own; its key has one.
    if (name === RESULT_GUARD) lines.push(lineOf(isNode(key) ? key : node))
  })
  return lines.toSorted((a, b) => a - b)
}

/** Number of Playwright test() calls in a file; used to keep tests out of files the runner would not match. */
export function countTests(source: string): number {
  return testCalls(source).calls.length
}
