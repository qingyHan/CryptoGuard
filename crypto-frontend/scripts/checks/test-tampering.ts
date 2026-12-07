/**
 * A test that rewrites the runner's record of its own result, or the matcher that judges it, turns a
 * failing assertion into a pass while every gate stays green. This rule follows, through the syntax
 * tree, the two objects that carry that record — Vitest's test context and Playwright's testInfo — and
 * `expect`, wherever a file that imports the runner (or any file under tests/e2e/) uses them.
 *
 * A context or testInfo binding is a parameter of a test, hook or fixture callback (by its position for
 * that API), the result of `test.info()`, or a parameter typed `TestContext` / `TestInfo`. Such a
 * binding may only be read from by name (`ctx.expect`, `testInfo.title`, `ctx['signal']`, a key held in
 * a string constant) or destructured; aliasing it, passing it on, spreading it, returning it or reading
 * it through a key that cannot be resolved is reported, because the rule could no longer follow it.
 *
 * Vitest (files that import `vitest`, and every `*.test.ts(x)`):
 *  - the context's `task`, `onTestFailed`, `onTestFinished` (and a suite's `tasks`, `file`, `suite`)
 *    are never read, and the same hooks and runner internals are never imported, statically or by
 *    `import()` / `vi.importActual`;
 *  - `expect` is only called or read by name: never aliased or passed on, and outside tests/support no
 *    `expect.extend`, `setState`, `addEqualityTesters` or `addSnapshotSerializer`, and no `chai`;
 *  - the prototype of an assertion, or of any value built from one (`Object(expect(x))`, a name holding
 *    it), is never read: no prototype reader, `constructor` or `__proto__` on it, and no prototype
 *    reader or `Symbol.for` used as a value; nor is the matcher registry's `Symbol.for` key. An
 *    assertion carried through a function's return value is not followed; the runtime guard compares
 *    the prototype before and after each test.
 * Playwright (files under tests/e2e/ or that import `@playwright/test`):
 *  - nothing is written to testInfo (assignment, update, `delete`, or `Object.assign` / `Reflect.set`
 *    and the other reflective writers with testInfo as the target), and its `errors` / `error` are only
 *    read, compared or asserted on, never aliased or changed in place;
 *  - the reflective writers are only called directly, so an alias cannot hide one.
 * Sample data in a test (`alert.status = 'ACKNOWLEDGED'`) is not testInfo and stays legal.
 */
import {
  callArguments,
  identifierName,
  isNode,
  nodeType,
  parseSource,
  stringValue,
  walk,
  type Node,
} from '../lib/ast.ts'
import type { Violation } from './red-line-rules.ts'

export const TEST_TAMPERING = {
  id: 'no-test-result-tampering',
  description:
    'Tests do not touch the runner’s record of a test (Vitest’s task, Playwright’s testInfo) and do not redefine or alias expect: each can turn a failing assertion into a pass. Custom matchers live in tests/support and are reviewed.',
} as const

const VITEST_ROOTS = new Set(['it', 'test', 'bench', 'beforeEach', 'afterEach', 'beforeAll', 'afterAll', 'aroundEach'])
const VITEST_FORBIDDEN_IMPORTS = new Set([
  'onTestFailed',
  'onTestFinished',
  'getCurrentTest',
  'getCurrentSuite',
  'createExpect',
  'chai',
])
const CONTEXT_FORBIDDEN_KEYS = new Set(['task', 'tasks', 'onTestFailed', 'onTestFinished', 'file', 'suite'])
const EXPECT_WRITERS = new Set(['extend', 'setState', 'addEqualityTesters', 'addSnapshotSerializer'])
const RESULT_LISTS = new Set(['errors', 'error'])
const MUTATING_METHODS = new Set(['push', 'pop', 'shift', 'unshift', 'splice', 'sort', 'reverse', 'fill', 'copyWithin'])
const REFLECTIVE_WRITERS: Readonly<Record<string, ReadonlySet<string>>> = {
  Object: new Set(['assign', 'defineProperty', 'defineProperties', 'setPrototypeOf']),
  Reflect: new Set(['set', 'defineProperty', 'deleteProperty', 'setPrototypeOf', 'apply']),
}
const CONTEXT_TYPES = new Set(['TestContext', 'TaskContext'])
const PROTOTYPE_READERS = new Set(['Object.getPrototypeOf', 'Reflect.getPrototypeOf'])
/** Readers that take an object and a key: with `constructor` or `__proto__` they reach the prototype too. */
const KEYED_READERS = new Set(['Reflect.get', 'Reflect.getOwnPropertyDescriptor', 'Object.getOwnPropertyDescriptor'])
const PROTOTYPE_KEYS = new Set(['constructor', '__proto__'])
/** Globals the runners and the result guards rely on; tests do not write to them. */
const BUILT_INS = new Set([
  'Object',
  'Reflect',
  'Function',
  'Array',
  'Promise',
  'Error',
  'Symbol',
  'JSON',
  'globalThis',
  'chai',
])
const WRAPPERS = new Set(['TsAsExpression', 'TsSatisfiesExpression', 'TsNonNullExpression', 'ParenthesisExpression'])
/** Type-only syntax is erased (`typeof expect` in a type); the expression wrappers keep their expression. */
const TYPE_ONLY =
  /^Ts(?!AsExpression$|NonNullExpression$|SatisfiesExpression$|ConstAssertion$|TypeAssertion$|InstantiationExpression$)/
const FUNCTIONS = new Set(['ArrowFunctionExpression', 'FunctionExpression', 'FunctionDeclaration'])

/** The setup files that guard the runner and the matchers; test-setup-wiring.test.ts locks what they do. */
const GUARDS = new Set(['scripts/lib/vitest-guards.ts', 'scripts/lib/vitest-matchers-guard.ts'])
/** The runtime guards may be handed a context or testInfo: that is how they are installed. */
const GUARD_MODULE = /(^|\/)result-guards(\.ts)?$/
/** Read-only uses of testInfo's error list besides asserting on it. */
const READS_ONLY = new Set(['JSON.stringify', 'String'])
/** A module of this project rather than a package: a callback imported from it is code the rule cannot see. */
const isOwnModule = (source: string): boolean => /^(\.{1,2}\/|@\/)/.test(source)
/** The guard's own self-test must write to the flag it freezes, to prove that the write throws. */
const SANCTIONED_TEST = {
  path: 'tests/scripts/checks/test-setup-wiring.test.ts',
  title: 'makes a runtime write to the flag throw',
}

const isRunnerModule = (source: string): boolean =>
  source === 'vitest' || source.startsWith('vitest/') || source.startsWith('@vitest/')

function unwrap(node: unknown): unknown {
  let current: unknown = node
  while (WRAPPERS.has(nodeType(current) ?? '') && isNode(current)) current = current['expression']
  return current
}

const list = (value: unknown): unknown[] => (Array.isArray(value) ? value : [])

/** A callee chain: `test.for(rows)` → root `test`, properties `['for']`. */
function chainOf(node: unknown): { root: string | undefined; properties: string[] } {
  const properties: string[] = []
  let current = unwrap(node)
  for (;;) {
    if (!isNode(current)) break
    const type = nodeType(current)
    if (type === 'MemberExpression') {
      properties.unshift(identifierName(current['property']) ?? '')
      current = unwrap(current['object'])
    } else if (type === 'CallExpression') {
      current = unwrap(current['callee'])
    } else if (type === 'OptionalChainingExpression') {
      current = unwrap(current['base'])
    } else {
      break
    }
  }
  return { root: identifierName(current), properties }
}

/** The type name of an annotated parameter: `(ctx: TestContext)` → "TestContext". */
function annotatedType(pattern: unknown): string | undefined {
  const annotation = isNode(pattern) ? pattern['typeAnnotation'] : undefined
  const type = isNode(annotation) ? annotation['typeAnnotation'] : undefined
  return isNode(type) && nodeType(type) === 'TsTypeReference' ? identifierName(type['typeName']) : undefined
}

/** Vitest Browser Mode providers: factories the configuration passes to `browser.provider`. */
const BROWSER_PROVIDERS: ReadonlySet<string> = new Set(['@vitest/browser-playwright'])

const sourceOf = (statement: Node): string => (isNode(statement['source']) ? String(statement['source']['value']) : '')

export function findTestTamperingViolations(path: string, content: string): Violation[] {
  if (!/\.tsx?$/.test(path) || GUARDS.has(path)) return []
  const { body, lineOf } = parseSource(content, path)
  const moduleStatements = body.filter((statement) =>
    /^(ImportDeclaration|ExportNamedDeclaration|ExportAllDeclaration)$/.test(nodeType(statement) ?? ''),
  )
  const sources = moduleStatements.map(sourceOf)
  const vitest = sources.some(isRunnerModule) || (/\.test\.tsx?$/.test(path) && !path.startsWith('tests/e2e/'))
  const playwright = sources.includes('@playwright/test') || path.startsWith('tests/e2e/')
  if (!vitest && !playwright) return []
  const testSupport = path.startsWith('tests/support/')

  const lines = content.split('\n')
  const exempt = new Set<number>()
  const violations: Violation[] = []
  /** SWC gives some nodes (`{ task: t }` in a pattern) no span; report them at their first child that has one. */
  const lineOfAny = (node: Node): number => {
    if (isNode(node['span'])) return lineOf(node)
    for (const child of Object.values(node)) {
      if (isNode(child) && !Array.isArray(child)) return lineOfAny(child)
    }
    return lineOf(node)
  }
  const report = (node: Node): void => {
    const line = lineOfAny(node)
    if (exempt.has(line) || violations.some((violation) => violation.line === line)) return
    violations.push({ rule: TEST_TAMPERING.id, path, line, text: (lines[line - 1] ?? '').trim() })
  }

  // String constants, so `ctx[KEY]` reads as `ctx.task` when `const KEY = 'task'`.
  const strings = new Map<string, string | undefined>()
  const collectStrings = (value: unknown): void => {
    if (Array.isArray(value)) {
      for (const item of value) collectStrings(item)
      return
    }
    if (!isNode(value)) return
    if (nodeType(value) === 'VariableDeclarator') {
      const name = identifierName(value['id'])
      const text = literalText(value['init'])
      if (name !== undefined) strings.set(name, strings.has(name) && strings.get(name) !== text ? undefined : text)
    }
    for (const [key, child] of Object.entries(value)) if (key !== 'span') collectStrings(child)
  }
  /** A key known before run time: `'task'`, `` `task` ``, or a constant holding one. */
  function literalText(node: unknown): string | undefined {
    const value = unwrap(node)
    const text = stringValue(value)
    if (text !== undefined) return text
    if (nodeType(value) === 'TemplateLiteral' && isNode(value) && list(value['expressions']).length === 0) {
      const first = list(value['quasis'])[0]
      return isNode(first) && typeof first['cooked'] === 'string' ? first['cooked'] : undefined
    }
    const name = identifierName(value)
    return name === undefined ? undefined : strings.get(name)
  }
  collectStrings(body)

  const memberKey = (member: Node): string | undefined => {
    const property = member['property']
    return nodeType(property) === 'Computed' && isNode(property)
      ? literalText(property['expression'])
      : identifierName(property)
  }
  /** `Object.getPrototypeOf`, `Symbol['for']`: a member chain of known names, or undefined. */
  const dottedName = (node: unknown): string | undefined => {
    const value = unwrap(node)
    if (nodeType(value) === 'Identifier') return identifierName(value)
    if (nodeType(value) !== 'MemberExpression' || !isNode(value)) return undefined
    const object = dottedName(value['object'])
    const key = memberKey(value)
    return object === undefined || key === undefined ? undefined : `${object}.${key}`
  }
  const patternKey = (property: Node): string | undefined => {
    const key = property['key']
    return nodeType(key) === 'Computed' && isNode(key)
      ? literalText(key['expression'])
      : (identifierName(key) ?? stringValue(key))
  }

  // Runner entry points: what the file imports (from the runner or from shared test support, which
  // re-exports or extends it), and what `.extend(…)` builds from them. Type names that mean a context
  // or testInfo, through import renames and aliases. Functions imported from this project's modules.
  const vitestRoots = new Set<string>()
  const playwrightRoots = new Set<string>()
  const contextTypes = new Set(CONTEXT_TYPES)
  const infoTypes = new Set(['TestInfo'])
  const ownImports = new Set<string>()
  const packageImports = new Set<string>()
  const guardFunctions = new Set<string>()
  for (const statement of body) {
    if (nodeType(statement) !== 'ImportDeclaration') continue
    const source = sourceOf(statement)
    for (const specifier of list(statement['specifiers']).filter(isNode)) {
      const local = identifierName(specifier['local']) ?? ''
      const imported = identifierName(specifier['imported']) ?? local
      if (vitest && VITEST_ROOTS.has(imported) && (source === 'vitest' || isOwnModule(source))) vitestRoots.add(local)
      if (playwright && imported === 'test') playwrightRoots.add(local)
      if (isRunnerModule(source) && CONTEXT_TYPES.has(imported)) contextTypes.add(local)
      if (imported === 'TestInfo') infoTypes.add(local)
      if (isOwnModule(source)) ownImports.add(local)
      else packageImports.add(local)
      if (GUARD_MODULE.test(source)) guardFunctions.add(local)
    }
  }
  for (const statement of body) {
    const declaration = nodeType(statement) === 'ExportDeclaration' ? statement['declaration'] : statement
    if (!isNode(declaration) || nodeType(declaration) !== 'TsTypeAliasDeclaration') continue
    const target = declaration['typeAnnotation']
    const aliased =
      isNode(target) && nodeType(target) === 'TsTypeReference' ? identifierName(target['typeName']) : undefined
    const name = identifierName(declaration['id']) ?? ''
    if (contextTypes.has(aliased ?? '')) contextTypes.add(name)
    if (infoTypes.has(aliased ?? '')) infoTypes.add(name)
  }

  // Functions declared in the file, so a callback passed by name (`afterEach(settle)`) is followed, and
  // the names of all its constants.
  const localFunctions = new Map<string, Node>()
  const constNames = new Set<string>()
  const collectFunctions = (value: unknown): void => {
    if (Array.isArray(value)) {
      for (const item of value) collectFunctions(item)
      return
    }
    if (!isNode(value)) return
    const type = nodeType(value)
    if (type === 'FunctionDeclaration') {
      const name = identifierName(value['identifier'])
      if (name !== undefined) localFunctions.set(name, value)
    }
    if (type === 'VariableDeclaration' && value['kind'] === 'const') {
      for (const declarator of list(value['declarations']).filter(isNode)) {
        const name = identifierName(declarator['id'])
        if (name !== undefined) constNames.add(name)
      }
    }
    if (type === 'VariableDeclarator') {
      const name = identifierName(value['id'])
      const init = unwrap(value['init'])
      if (name !== undefined && isNode(init) && FUNCTIONS.has(nodeType(init) ?? '')) localFunctions.set(name, init)
    }
    for (const [key, child] of Object.entries(value)) if (key !== 'span') collectFunctions(child)
  }
  collectFunctions(body)
  const collectExtended = (value: unknown): void => {
    if (Array.isArray(value)) {
      for (const item of value) collectExtended(item)
      return
    }
    if (!isNode(value)) return
    if (nodeType(value) === 'VariableDeclarator') {
      const { root, properties } = chainOf(value['init'])
      const name = identifierName(value['id'])
      if (name !== undefined && root !== undefined && properties.includes('extend')) {
        if (vitestRoots.has(root)) vitestRoots.add(name)
        if (playwrightRoots.has(root)) playwrightRoots.add(name)
      }
    }
    for (const [key, child] of Object.entries(value)) if (key !== 'span') collectExtended(child)
  }
  collectExtended(body)
  collectExtended(body) // an extension of an extension

  /** `test.info()` */
  const isInfoCall = (node: unknown): boolean => {
    if (!playwright || nodeType(node) !== 'CallExpression' || !isNode(node)) return false
    const { root, properties } = chainOf(node['callee'])
    return root !== undefined && playwrightRoots.has(root) && properties.join('.') === 'info'
  }
  /** Names given to `test.info()` anywhere in the file: `const info = test.info()`. */
  const infoNames = new Set<string>()
  const collectInfoNames = (value: unknown): void => {
    if (Array.isArray(value)) {
      for (const item of value) collectInfoNames(item)
      return
    }
    if (!isNode(value)) return
    const name = identifierName(value['id'])
    if (nodeType(value) === 'VariableDeclarator' && name !== undefined && isInfoCall(unwrap(value['init'])))
      infoNames.add(name)
    for (const [key, child] of Object.entries(value)) if (key !== 'span') collectInfoNames(child)
  }
  collectInfoNames(body)

  type Kind = 'context' | 'testInfo'
  /**
   * The function a callback argument stands for: written in place, or declared in this file and passed
   * by name. A callback from another module of the project, or reached through a member, is code the
   * rule cannot see, so it is reported.
   */
  const callback = (arg: unknown): Node | undefined => {
    const value = unwrap(arg)
    if (!isNode(value)) return undefined
    const type = nodeType(value) ?? ''
    if (FUNCTIONS.has(type)) return value
    const name = identifierName(value)
    if (name !== undefined) {
      if (localFunctions.has(name)) return localFunctions.get(name)
      // A package's function (`cleanup`) or a constant of this file (a title, options) is fine; a
      // parameter, a variable or a function from another module of the project could be anything.
      if (ownImports.has(name) || (!packageImports.has(name) && !constNames.has(name))) report(value)
      return undefined
    }
    // `wrap(cb)`, `helpers.settle`: whatever they produce is code the rule cannot see.
    if (type === 'CallExpression' || type === 'MemberExpression' || type === 'ConditionalExpression') report(value)
    return undefined
  }
  /** Which parameter of each callback of a runner call is a context or testInfo. */
  const callbackParameters = (call: Node): { fn: Node; index: number; kind: Kind }[] => {
    const { root, properties } = chainOf(call['callee'])
    if (root === undefined || (!vitestRoots.has(root) && !playwrightRoots.has(root))) return []
    // each/for 的第一阶段只接收参数表；第二阶段的测试回调仍照常检查。
    if (
      vitestRoots.has(root) &&
      ['each', 'for'].includes(properties.at(-1) ?? '') &&
      nodeType(unwrap(call['callee'])) === 'MemberExpression'
    )
      return []
    const fns = callArguments(call)
      .map(callback)
      .filter((fn): fn is Node => fn !== undefined)
    // Fixtures: `{ name: fn }`, `{ name: [fn, { auto: true }] }`, or a method.
    const fixtures = (index: number, kind: Kind): { fn: Node; index: number; kind: Kind }[] =>
      callArguments(call)
        .map(unwrap)
        .filter(isNode)
        .filter((arg) => nodeType(arg) === 'ObjectExpression')
        .flatMap((object) => list(object['properties']).filter(isNode))
        .flatMap((property) => {
          if (nodeType(property) === 'MethodProperty') return [{ fn: property, index, kind }]
          let value = unwrap(property['value'])
          if (nodeType(value) === 'ArrayExpression' && isNode(value)) {
            const first = list(value['elements'])[0]
            value = isNode(first) ? first['expression'] : undefined
          }
          const fn = callback(value)
          return fn === undefined ? [] : [{ fn, index, kind }]
        })
    if (vitestRoots.has(root)) {
      if (properties.at(-1) === 'extend') return fixtures(0, 'context')
      if (properties.includes('each') || properties.includes('describe')) return []
      const index = properties.includes('for') ? 1 : 0
      return fns.map((fn) => ({ fn, index, kind: 'context' }))
    }
    if (playwrightRoots.has(root)) {
      if (properties.at(-1) === 'extend') return fixtures(2, 'testInfo')
      if (properties.some((property) => ['describe', 'step', 'use', 'info'].includes(property))) return []
      return fns.map((fn) => ({ fn, index: 1, kind: 'testInfo' }))
    }
    return []
  }

  /** Checks a destructuring of a context or testInfo; returns the shorthand `expect` it binds, if any. */
  const checkPattern = (pattern: Node, kind: Kind, allowedExpects: Set<Node>): void => {
    for (const property of list(pattern['properties']).filter(isNode)) {
      if (nodeType(property) === 'RestElement') {
        report(property)
        continue
      }
      const key = patternKey(property)
      const forbidden = kind === 'context' ? CONTEXT_FORBIDDEN_KEYS : RESULT_LISTS
      if (key === undefined || forbidden.has(key)) report(property)
      // The context's own `expect`, shorthand or renamed (`{ expect: check }`), is an expect like any other.
      if (kind === 'context' && key === 'expect') {
        const binding = nodeType(property) === 'AssignmentPatternProperty' ? property['key'] : property['value']
        const name = identifierName(binding)
        if (isNode(binding) && name !== undefined) {
          allowedExpects.add(binding)
          expectNames.add(name)
        }
      }
    }
  }

  const allowedExpects = new Set<Node>()
  /** Names that hold an expect: the import, and an expect taken from a test context. */
  const expectNames = new Set(['expect'])
  /** An assertion object: `expect(x)`, `expect.soft(x)`, `expect(x).not`, `ctx.expect(x).resolves`. */
  const isAssertion = (node: unknown): boolean => {
    const { root, properties } = chainOf(node)
    return nodeType(unwrap(node)) !== 'Identifier' && (expectNames.has(root ?? '') || properties.includes('expect'))
  }
  /** Names given a value built from an assertion: `const a = expect(1)`, `const o = Object(expect(1))`. */
  const assertionNames = new Set<string>()
  /**
   * An assertion object or any value built from one outside a function: `Object(expect(x))`,
   * `[expect(x)][0]`, a name holding one. Each leads to the same prototype as the assertion itself.
   */
  const holdsAssertion = (node: unknown): boolean => {
    const value = unwrap(node)
    if (!isNode(value)) return false
    if (isAssertion(value)) return true
    if (nodeType(value) === 'Identifier') return assertionNames.has(identifierName(value) ?? '')
    if (FUNCTIONS.has(nodeType(value) ?? '')) return false
    return Object.entries(value).some(
      ([key, child]) => key !== 'span' && (Array.isArray(child) ? child.some(holdsAssertion) : holdsAssertion(child)),
    )
  }

  /**
   * Visits `value` knowing its parent and the parent's field holding it, with the context and testInfo
   * names in scope.
   */
  const visit = (value: unknown, parent: Node | undefined, field: string, scope: ReadonlyMap<string, Kind>): void => {
    if (Array.isArray(value)) {
      for (const item of value) visit(item, parent, field, scope)
      return
    }
    if (!isNode(value)) return
    const type = nodeType(value) ?? ''
    if (TYPE_ONLY.test(type)) return
    // SWC wraps call arguments and array elements in untyped `{ spread, expression }` records.
    if (type === '') {
      for (const [key, child] of Object.entries(value)) if (key !== 'span') visit(child, parent, field, scope)
      return
    }

    if (type === 'ImportDeclaration' || (type === 'ExportNamedDeclaration' && isNode(value['source']))) {
      checkImport(value)
      return
    }
    // `export * from 'vitest'` hands out every hook and internal under names nobody can follow.
    if (type === 'ExportAllDeclaration') {
      if (vitest && isRunnerModule(sourceOf(value)) && sourceOf(value) !== 'vitest/config') report(value)
      return
    }
    if (type === 'CallExpression') checkCall(value, scope)

    // A function: its parameters may bind a context or testInfo, by position or by type.
    if (FUNCTIONS.has(type) || type === 'MethodProperty') {
      const inner = new Map(scope)
      const params = list(value['params']).map((param) =>
        nodeType(param) === 'Parameter' && isNode(param) ? param['pat'] : param,
      )
      const role = roles.get(value)
      // `arguments[0]` in a callback is its context (or testInfo) under another name.
      if (role !== undefined && nodeType(value) !== 'ArrowFunctionExpression') inner.set('arguments', role.kind)
      params.forEach((pattern, index) => {
        if (!isNode(pattern)) return
        const typeName = annotatedType(pattern)
        const kind: Kind | undefined =
          role !== undefined && role.index === index
            ? role.kind
            : vitest && contextTypes.has(typeName ?? '')
              ? 'context'
              : playwright && infoTypes.has(typeName ?? '')
                ? 'testInfo'
                : undefined
        if (kind === undefined) return
        const name = identifierName(pattern)
        if (name !== undefined) inner.set(name, kind)
        else if (nodeType(pattern) === 'ObjectPattern') checkPattern(pattern, kind, allowedExpects)
        else report(pattern)
      })
      for (const [key, child] of Object.entries(value)) if (key !== 'span') visit(child, value, key, inner)
      return
    }

    if (type === 'VariableDeclarator') {
      // Destructuring a context or testInfo is checked like a destructured parameter.
      const id = value['id']
      const bound = boundKind(value['init'], scope)
      if (bound !== undefined && isNode(id) && nodeType(id) === 'ObjectPattern') checkPattern(id, bound, allowedExpects)
      if (vitest && holdsAssertion(value['init'])) {
        const name = identifierName(id)
        if (name !== undefined) assertionNames.add(name)
        // `const { constructor } = expect(x)` reads the prototype's constructor like `.constructor` does.
        if (isNode(id) && nodeType(id) === 'ObjectPattern') {
          for (const property of list(id['properties']).filter(isNode)) {
            const key = nodeType(property) === 'RestElement' ? undefined : patternKey(property)
            if (key === undefined || PROTOTYPE_KEYS.has(key)) report(property)
          }
        }
      }
      // `const { getPrototypeOf } = Object` takes a prototype reader out of sight of the checks below.
      const owner = identifierName(unwrap(value['init'])) ?? ''
      if (vitest && (owner === 'Object' || owner === 'Reflect') && isNode(id) && nodeType(id) === 'ObjectPattern') {
        for (const property of list(id['properties']).filter(isNode)) {
          const key = nodeType(property) === 'RestElement' ? undefined : patternKey(property)
          if (key === undefined || PROTOTYPE_READERS.has(`${owner}.${key}`)) report(property)
        }
      }
    }

    if (type === 'Identifier') checkIdentifier(value, parent, field, scope)
    if (type === 'MemberExpression') checkMember(value, parent, field, scope)
    if (
      type === 'AssignmentExpression' ||
      type === 'UpdateExpression' ||
      (type === 'UnaryExpression' && value['operator'] === 'delete')
    ) {
      const target = type === 'AssignmentExpression' ? value['left'] : value['argument']
      if (playwright && rootKind(target, scope) === 'testInfo') report(value)
      if (BUILT_INS.has(chainOf(target).root ?? '') && nodeType(unwrap(target)) !== 'Identifier') report(value)
    }
    // A retry would rerun a failed test until it passes; flaky tests are fixed instead.
    if (vitest && type === 'KeyValueProperty' && patternKey(value) === 'retry') report(value)

    for (const [key, child] of Object.entries(value)) if (key !== 'span') visit(child, value, key, scope)
  }

  const roles = new Map<Node, { index: number; kind: Kind }>()

  /** The kind of binding an expression produces: `test.info()` is testInfo, a bound name is its kind. */
  const boundKind = (node: unknown, scope: ReadonlyMap<string, Kind>): Kind | undefined => {
    const value = unwrap(node)
    const name = identifierName(value)
    if (name !== undefined) return scope.get(name) ?? (infoNames.has(name) ? 'testInfo' : undefined)
    return isInfoCall(value) ? 'testInfo' : undefined
  }
  /** The kind of the object a member chain starts from: `testInfo.errors.length` → testInfo. */
  const rootKind = (node: unknown, scope: ReadonlyMap<string, Kind>): Kind | undefined => {
    let current = unwrap(node)
    while (
      isNode(current) &&
      (nodeType(current) === 'MemberExpression' || nodeType(current) === 'OptionalChainingExpression')
    ) {
      current = unwrap(nodeType(current) === 'MemberExpression' ? current['object'] : current['base'])
    }
    // `(info.errors || []).length = 0` writes through whichever operand is taken.
    if (
      isNode(current) &&
      nodeType(current) === 'BinaryExpression' &&
      /^(\|\||\?\?|&&)$/.test(String(current['operator']))
    ) {
      return rootKind(current['left'], scope) ?? rootKind(current['right'], scope)
    }
    if (isNode(current) && nodeType(current) === 'ConditionalExpression') {
      return rootKind(current['consequent'], scope) ?? rootKind(current['alternate'], scope)
    }
    return boundKind(current, scope)
  }

  const checkImport = (statement: Node): void => {
    const source = isNode(statement['source']) ? String(statement['source']['value']) : ''
    if (!vitest || !isRunnerModule(source) || source === 'vitest/config') return
    // The Browser Mode provider is configured in the Vitest configuration, and only there.
    if (path === 'vite.config.ts' && BROWSER_PROVIDERS.has(source)) return
    if (source !== 'vitest') {
      report(statement)
      return
    }
    for (const specifier of list(statement['specifiers']).filter(isNode)) {
      // `import * as v from 'vitest'` reaches expect and the hooks under names this rule cannot follow.
      if (!/^(ImportSpecifier|ExportSpecifier)$/.test(nodeType(specifier) ?? '')) report(specifier)
      // An import names `imported` and `local`; a re-export names `orig` and `exported`.
      const local =
        identifierName(specifier['local']) ?? identifierName(specifier['exported']) ?? identifierName(specifier['orig'])
      const imported = identifierName(specifier['imported']) ?? identifierName(specifier['orig']) ?? local ?? ''
      if (VITEST_FORBIDDEN_IMPORTS.has(imported) && !(testSupport && imported === 'chai')) report(specifier)
      if (imported === 'expect' && local !== 'expect') report(specifier)
    }
  }

  const checkCall = (call: Node, scope: ReadonlyMap<string, Kind>): void => {
    const callee = unwrap(call['callee'])
    const args = callArguments(call)
    if (vitest) {
      // `Object.getPrototypeOf(expect(x))` is the prototype every assertion's matchers live on, also
      // when called through `.call` / `.apply` or read with a key (`Reflect.get(expect(x), '__proto__')`);
      // `Symbol.for('$$jest-matchers-object')` is where the matchers and testers are registered.
      const calleeName = dottedName(callee) ?? ''
      const reader = calleeName.replace(/\.(call|apply)$/, '')
      const targets = reader === calleeName ? args.slice(0, 1) : args.slice(1)
      if (PROTOTYPE_READERS.has(reader) && targets.some(holdsAssertion)) report(call)
      if (KEYED_READERS.has(reader) && holdsAssertion(targets[0])) {
        const key = literalText(targets[1])
        if (key === undefined || PROTOTYPE_KEYS.has(key)) report(call)
      }
      if (reader === 'Symbol.for' && targets.some((arg) => /matchers-object/.test(literalText(arg) ?? ''))) report(call)
    }
    // Rewriting a built-in (`Object.defineProperty = …`, `Object.assign(Object, …)`) changes what the
    // runner and its guards rely on.
    if (nodeType(callee) === 'MemberExpression' && isNode(callee)) {
      const owner = identifierName(callee['object']) ?? ''
      const isWriter = REFLECTIVE_WRITERS[owner]?.has(memberKey(callee) ?? '') === true
      if (isWriter && BUILT_INS.has(chainOf(args[0]).root ?? '')) report(call)
    }
    // `import('vitest')`, `vi.importActual('vitest')`, `vi.mock('@vitest/runner')`.
    const loaded =
      nodeType(callee) === 'Import' || (nodeType(callee) === 'MemberExpression' && chainOf(callee).root === 'vi')
    const specifier = literalText(args[0])
    if (vitest && loaded && specifier !== undefined && isRunnerModule(specifier)) report(call)
    // Reflective writers aimed at testInfo.
    if (playwright && nodeType(callee) === 'MemberExpression' && isNode(callee)) {
      const owner = identifierName(callee['object']) ?? ''
      if (
        REFLECTIVE_WRITERS[owner]?.has(memberKey(callee) ?? '') === true &&
        args.some((arg) => rootKind(arg, scope) === 'testInfo')
      ) {
        report(call)
      }
    }
  }

  const checkIdentifier = (
    identifier: Node,
    parent: Node | undefined,
    field: string,
    scope: ReadonlyMap<string, Kind>,
  ): void => {
    const name = identifierName(identifier) ?? ''
    const parentType = nodeType(parent) ?? ''
    // A property key or member name is not a use of a binding: `{ expect: 1 }`, `a.expect`.
    if (parentType === 'MemberExpression' && field === 'property') return
    if (
      /^(KeyValueProperty|KeyValuePatternProperty|MethodProperty|AssignmentPatternProperty)$/.test(parentType) &&
      field === 'key'
    ) {
      if (parentType !== 'AssignmentPatternProperty' || name !== 'expect' || allowedExpects.has(identifier)) return
    }
    if (parentType === 'KeyValuePatternProperty' && field === 'value' && allowedExpects.has(identifier)) return
    // A declaration is not a use: the parameter itself, `const info = test.info()`.
    if (parentType === 'Parameter' || field === 'params' || (parentType === 'VariableDeclarator' && field === 'id')) {
      if (!expectNames.has(name) || !vitest) return
    }

    const kind = scope.get(name)
    if (kind !== undefined) {
      const isRead = parentType === 'MemberExpression' && field === 'object'
      const isDestructured =
        parentType === 'VariableDeclarator' && field === 'init' && nodeType(parent?.['id']) === 'ObjectPattern'
      // Comparing or testing a binding reads nothing off it.
      const isCompared =
        parentType === 'BinaryExpression' || (parentType === 'UnaryExpression' && parent?.['operator'] === 'typeof')
      // Installing a runtime guard hands the binding to the guard: `guardPlaywrightResult(testInfo)`.
      const isGuarded =
        parentType === 'CallExpression' &&
        field === 'arguments' &&
        guardFunctions.has(identifierName(unwrap(parent?.['callee'])) ?? '')
      if (!isRead && !isDestructured && !isCompared && !isGuarded) report(identifier)
      return
    }
    if (playwright && (name === 'Object' || name === 'Reflect')) {
      // Only a direct call of a reflective writer can be checked for its target.
      const isDirect = parentType === 'MemberExpression' && field === 'object'
      if (!isDirect) report(identifier)
      return
    }
    if (!vitest || !expectNames.has(name)) return
    if (parentType === 'CallExpression' && field === 'callee') return
    if (parentType === 'MemberExpression' && field === 'object' && parent !== undefined) {
      const key = memberKey(parent)
      if (key === undefined || (EXPECT_WRITERS.has(key) && !testSupport)) report(parent)
      return
    }
    if (parentType === 'AssignmentPatternProperty' && allowedExpects.has(identifier)) return
    report(identifier) // aliased, passed as an argument, spread, returned, redeclared…
  }

  const checkMember = (
    member: Node,
    parent: Node | undefined,
    field: string,
    scope: ReadonlyMap<string, Kind>,
  ): void => {
    const object = unwrap(member['object'])
    const kind = boundKind(object, scope)
    const key = memberKey(member)
    // `expect(x).constructor.prototype`, `expect(x).__proto__`: the matchers' prototype by another route.
    if (vitest && PROTOTYPE_KEYS.has(key ?? '') && holdsAssertion(object)) report(member)
    // A prototype reader or `Symbol.for` used as a value (`items.map(Object.getPrototypeOf)`, an alias)
    // hides what it is applied to; only direct calls, `.call` and `.apply` are checked above.
    const dotted = dottedName(member) ?? ''
    if (vitest && (PROTOTYPE_READERS.has(dotted) || dotted === 'Symbol.for')) {
      const parentType = nodeType(parent) ?? ''
      const isCalled = parentType === 'CallExpression' && field === 'callee'
      const isCalledThrough =
        parentType === 'MemberExpression' &&
        field === 'object' &&
        parent !== undefined &&
        /^(call|apply)$/.test(memberKey(parent) ?? '')
      if (!isCalled && !isCalledThrough) report(member)
    }
    if (kind === 'context' && (key === undefined || CONTEXT_FORBIDDEN_KEYS.has(key))) report(member)
    // `ctx.expect`: called or read by name like the imported expect, never aliased or extended.
    if (kind === 'context' && key === 'expect') {
      const parentType = nodeType(parent) ?? ''
      if (parentType === 'MemberExpression' && field === 'object' && parent !== undefined) {
        const used = memberKey(parent)
        if (used === undefined || (EXPECT_WRITERS.has(used) && !testSupport)) report(parent)
      } else if (!(parentType === 'CallExpression' && field === 'callee')) {
        report(member)
      }
    }
    if (kind === 'testInfo' && key === undefined) report(member)
    // A writer such as Object.assign used as a value (`.call`, an alias, an argument) hides its target.
    const owner = identifierName(object) ?? ''
    if (
      playwright &&
      REFLECTIVE_WRITERS[owner]?.has(key ?? '') === true &&
      !(nodeType(parent) === 'CallExpression' && field === 'callee')
    ) {
      report(member)
    }
    // testInfo.errors / testInfo.error: read, compared or asserted on, never aliased or changed in place.
    if (kind === 'testInfo' && RESULT_LISTS.has(key ?? '')) {
      const parentType = nodeType(parent) ?? ''
      const method =
        parentType === 'MemberExpression' && field === 'object' && parent !== undefined ? memberKey(parent) : undefined
      const callee = parentType === 'CallExpression' && field === 'arguments' ? unwrap(parent?.['callee']) : undefined
      const calleeChain = chainOf(callee)
      const calleeName = [calleeChain.root, ...calleeChain.properties].join('.')
      const isAsserted = callee !== undefined && (identifierName(callee) === 'expect' || READS_ONLY.has(calleeName))
      const isRead =
        (method !== undefined && !MUTATING_METHODS.has(method)) ||
        isAsserted ||
        /^(BinaryExpression|UnaryExpression|IfStatement|ConditionalExpression|TemplateLiteral)$/.test(parentType)
      if (!isRead) report(member)
    }
  }

  if (path === SANCTIONED_TEST.path) {
    for (const statement of body) {
      const call = unwrap(isNode(statement) ? statement['expression'] : undefined)
      const walkCalls = (value: unknown): void => {
        if (Array.isArray(value)) {
          for (const item of value) walkCalls(item)
          return
        }
        if (!isNode(value)) return
        if (nodeType(value) === 'CallExpression' && identifierName(value['callee']) === 'it') {
          if (literalText(callArguments(value)[0]) === SANCTIONED_TEST.title) {
            const span = value['span']
            const end = isNode(span) && typeof span['end'] === 'number' ? span['end'] : 0
            for (let line = lineOf(value); line <= lineOf({ span: { start: end - 1 } }); line += 1) exempt.add(line)
          }
        }
        for (const [key, child] of Object.entries(value)) if (key !== 'span') walkCalls(child)
      }
      walkCalls(call)
    }
  }

  // Every runner call is read first, so a callback declared above the call that passes it is known.
  walk(body, (node) => {
    if (nodeType(node) !== 'CallExpression') return
    for (const role of callbackParameters(node)) roles.set(role.fn, { index: role.index, kind: role.kind })
  })
  visit(body, undefined, 'body', new Map())
  return violations.toSorted((a, b) => a.line - b.line)
}
