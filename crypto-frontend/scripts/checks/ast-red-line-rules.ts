/**
 * Syntax-level red lines for production TypeScript (everything under src/; tests live under tests/).
 *
 * The line-based rules in red-line-rules.ts match how code is usually written. These rules match what
 * the code refers to, through SWC's syntax tree and lexical scopes (ast-scope.ts):
 *  - a global is flagged where it is used as one: a free identifier (`fetch(...)`, `process.env`) that
 *    no enclosing scope declares, or a property read off a global object (`navigator.userAgent`,
 *    `window['fetch']`, `'webdriver' in navigator`, `Reflect.get(document, 'cookie')`,
 *    `document.defaultView.navigator.webdriver`);
 *  - a global object may not be aliased (`const g = globalThis`, `fn(window)`, `const { x } = window`)
 *    or indexed with a computed key (`globalThis[name]`), and a module may not `declare` names — the
 *    two ways a file could otherwise make a global look local;
 *  - a property that injects HTML is flagged on any object, however it is spelled.
 * Local declarations, keys of ordinary data, class members, type positions, JSX component names,
 * import/export specifiers and comments are not uses, so business words stay legal.
 *
 * What these rules promise (05, opening note): common spellings, their known variants and the obvious
 * evasions (shadowing, aliasing, computed keys, re-exports). A name assembled at runtime ('inner' +
 * 'HTML') or a value smuggled through an unrelated API is deliberate evasion, which review catches.
 */
import { callArguments, identifierName, isNode, nodeType, parseSource, stringValue, type Node } from '../lib/ast.ts'
import {
  blockScope,
  catchScope,
  functionScope,
  isDeclared,
  isFunctionLike,
  moduleScope,
  type Scope,
} from './ast-scope.ts'
import { namesAColour } from './named-colours.ts'
import { queriesExportProblems } from './queries-exports.ts'
import { CLASS_BUILDERS, classLists, constantsOf } from './class-lists.ts'
import { drawsThinGraphicMark } from './semantic-marks.ts'
import type { RedLineRule, Violation } from './red-line-rules.ts'

type Applies = RedLineRule['appliesTo']

const isProductionScript: Applies = (path) => path.startsWith('src/') && /\.tsx?$/.test(path) && !path.endsWith('.d.ts')
const outside =
  (...prefixes: string[]): Applies =>
  (path) =>
    isProductionScript(path) && !prefixes.some((prefix) => path.startsWith(prefix))

interface AstRule {
  id: string
  description: string
  appliesTo: Applies
  /** Globals whose free use (not declared in any enclosing scope) is a violation. */
  freeGlobals?: ReadonlySet<string>
  /** Properties that are violations when taken off a global object or tested with `in` on one. */
  globalProperties?: ReadonlySet<string>
  /** Properties that are violations on any object: member, object key, JSX attribute or Reflect argument. */
  anyProperties?: ReadonlySet<string>
  /** Text that marks automation detection when an environment value is compared with or searched for it. */
  probeText?: RegExp
}

const NETWORK = ['fetch', 'XMLHttpRequest', 'WebSocket', 'EventSource', 'WebTransport', 'RTCPeerConnection']
const BEACONS = ['Worker', 'SharedWorker', 'Image', 'Audio', 'importScripts']
const STORAGE = ['localStorage', 'sessionStorage', 'indexedDB', 'cookieStore', 'caches', 'history']

export const AST_RED_LINE_RULES: readonly AstRule[] = [
  {
    id: 'no-raw-html',
    description: 'Raw HTML injection is forbidden; render Markdown through the sanitising renderer.',
    appliesTo: isProductionScript,
    freeGlobals: new Set(['eval', 'DOMParser']),
    globalProperties: new Set(['write', 'writeln', 'eval', 'DOMParser', 'execCommand']),
    anyProperties: new Set([
      'innerHTML',
      'outerHTML',
      'insertAdjacentHTML',
      'setHTMLUnsafe',
      'parseHTMLUnsafe',
      'createContextualFragment',
      'dangerouslySetInnerHTML',
      'srcdoc',
      'srcDoc',
    ]),
  },
  {
    id: 'no-test-awareness',
    description: 'Production code must not detect or adapt to a test or automation environment.',
    appliesTo: isProductionScript,
    freeGlobals: new Set(['process', 'Cypress', 'Deno', '__vitest_worker__', '__playwright__binding__']),
    globalProperties: new Set([
      'process',
      'webdriver',
      'plugins',
      'Cypress',
      'Deno',
      '__playwright__binding__',
      '__pwInitScripts',
      '__vitest_worker__',
      '_phantom',
      'callPhantom',
      '__nightmare',
      'domAutomation',
    ]),
    probeText: /headless|playwright|puppeteer|webdriver|selenium|cypress|vitest|jsdom|phantom/i,
  },
  {
    id: 'no-user-agent-sniffing',
    description:
      'navigator.userAgent is read only by src/shared/lib/telemetry, whose error reports carry it (契约 A-34); nothing else may read or branch on it.',
    appliesTo: outside('src/shared/lib/telemetry/'),
    globalProperties: new Set(['userAgent']),
  },
  {
    id: 'network-through-transport',
    description: 'Only shared/lib/http and shared/lib/realtime open network connections.',
    appliesTo: outside('src/shared/lib/http/', 'src/shared/lib/realtime/'),
    freeGlobals: new Set([...NETWORK, ...BEACONS]),
    globalProperties: new Set([...NETWORK, ...BEACONS, 'sendBeacon']),
  },
  {
    id: 'no-direct-web-storage',
    description:
      'Browser storage, cookies and history state are only touched by src/shared/lib/storage (history belongs to the router).',
    appliesTo: outside('src/shared/lib/storage/'),
    freeGlobals: new Set(STORAGE),
    globalProperties: new Set([...STORAGE, 'cookie', 'storage', 'name']),
  },
]

/** Constructs checked by shape rather than by name, reported under these rule ids. */
const STRUCTURAL = {
  dynamicImport: 'network-through-transport',
  dynamicFunction: 'no-raw-html',
  tokenWrite: 'tokens-declared-only-in-tokens-css',
  inlineDesign: 'no-design-values-in-inline-style',
  namedColour: 'no-hard-coded-colour',
  queriesExport: 'queries-export-only-own-factories',
  globalAlias: 'no-global-object-alias',
  ambient: 'no-ambient-declarations',
  semanticLine: 'semantic-lines-use-fg',
} as const

export const STRUCTURAL_DESCRIPTIONS: Readonly<Record<string, string>> = {
  'no-design-values-in-inline-style':
    'Inline style carries runtime geometry only, as an object literal; colour, type, radius and elevation come from tokens (05 §4.5).',
  'no-global-object-alias':
    'Global objects (window, globalThis, document, navigator, …) are used directly: never aliased, destructured, passed around or indexed with a computed key, which would hide what is read off them.',
  'no-ambient-declarations':
    'Modules do not `declare` a const, let, var, function or class: an ambient binding makes a global look local. Types for globals belong in a .d.ts file; module augmentation is allowed.',
}

const GLOBAL_OBJECTS = new Set(['window', 'globalThis', 'self', 'document', 'navigator', 'top', 'parent', 'frames'])
/** Properties that lead from one global object to another: `document.defaultView`, `window.navigator`. */
const GLOBAL_HOPS = new Set([...GLOBAL_OBJECTS, 'defaultView'])
/** Properties that reach a global object from any element or document. */
const DOCUMENT_HOPS = new Set(['ownerDocument', 'defaultView'])
/**
 * `view` is the window on every UI event (`event.view.navigator`), but also a common business word.
 * It counts as a window only before a property that names something of the window; these are too
 * generic to tell a view model from the window. Only the member chain is followed: an alias
 * (`const w = e.view`) or a destructured `view` looks exactly like a view model, so review catches those.
 */
const GENERIC_ON_VIEW = new Set(['name', 'storage', 'history', 'plugins', 'process', 'write', 'writeln', 'eval'])
/** Inline-style keys (camelCase) that are design decisions rather than runtime geometry. */
const DESIGN_STYLE_KEYS =
  /^(color|background(Color|Image)?|border(Top|Right|Bottom|Left)?(Color|Radius|Style)?|border(Top|Bottom)(Left|Right)Radius|outline(Color)?|boxShadow|textShadow|fill|stroke|font(Size|Family|Weight|Style)?|lineHeight|letterSpacing|textDecorationColor|caretColor|accentColor|webkitTextFillColor|webkitTextStrokeColor)$/
/** Keys and SVG/JSX attributes whose string value is a colour. */
const COLOUR_KEYS =
  /^(color|background(Color)?|border(Top|Right|Bottom|Left)?Color|fill|stroke|stopColor|floodColor|lightingColor|outlineColor|textDecorationColor|caretColor|accentColor|columnRuleColor)$/
/** SVG/JSX attributes that draw lines or text, which must use the -fg tier of a semantic colour. */
const LINE_ATTRIBUTES = /^(stroke|color|stopColor)$/
const GRAPHIC_TIER = /var\(--cg-(critical|high|warning|info|consensus|drift|quarantine|up|down)\)/

const SEARCH_METHODS = new Set([
  'includes',
  'indexOf',
  'lastIndexOf',
  'startsWith',
  'endsWith',
  'match',
  'matchAll',
  'search',
  'test',
])
const REFLECTIVE = new Set(['get', 'set', 'has', 'defineProperty', 'getOwnPropertyDescriptor', 'deleteProperty'])
const COMPARISON = new Set(['===', '!==', '==', '!='])
const WRAPPERS = new Set([
  'TsAsExpression',
  'TsSatisfiesExpression',
  'TsConstAssertion',
  'TsNonNullExpression',
  'ParenthesisExpression',
])
/** Type-only syntax is erased; the expression wrappers keep their runtime expression. */
const TYPE_ONLY =
  /^Ts(?!AsExpression$|NonNullExpression$|SatisfiesExpression$|ConstAssertion$|TypeAssertion$|InstantiationExpression$)/
const MEMBER_DEFINITIONS = new Set([
  'ClassProperty',
  'PrivateProperty',
  'ClassMethod',
  'PrivateMethod',
  'MethodProperty',
  'GetterProperty',
  'SetterProperty',
])

function unwrap(node: unknown): unknown {
  let current: unknown = node
  while (WRAPPERS.has(nodeType(current) ?? '') && isNode(current)) current = current['expression']
  if (nodeType(current) === 'JSXExpressionContainer' && isNode(current)) return unwrap(current['expression'])
  return current
}

function templateText(node: unknown): string | undefined {
  if (nodeType(node) !== 'TemplateLiteral' || !isNode(node)) return undefined
  const quasis = node['quasis']
  const expressions = node['expressions']
  if (!Array.isArray(quasis) || (Array.isArray(expressions) && expressions.length > 0)) return undefined
  const first: unknown = quasis[0]
  return isNode(first) && typeof first['cooked'] === 'string' ? first['cooked'] : undefined
}

/** A string known at compile time, seen through `as`, `satisfies`, `!`, parentheses and `{…}` in JSX. */
function literalText(node: unknown): string | undefined {
  const value = unwrap(node)
  return stringValue(value) ?? templateText(value)
}

/** The fixed start of a string: `'--cg-x'`, `` `--cg-${n}` `` and `'--cg-' + n` all start with "--cg-". */
function literalPrefix(node: unknown): string | undefined {
  const value = unwrap(node)
  const whole = literalText(value)
  if (whole !== undefined) return whole
  if (nodeType(value) === 'TemplateLiteral' && isNode(value)) {
    const quasis = value['quasis']
    const first: unknown = Array.isArray(quasis) ? quasis[0] : undefined
    return isNode(first) && typeof first['cooked'] === 'string' ? first['cooked'] : undefined
  }
  if (nodeType(value) === 'BinaryExpression' && isNode(value) && value['operator'] === '+')
    return literalPrefix(value['left'])
  return undefined
}

/** `a.b` → "b"; `a['b']` / ``a[`b`]`` → "b"; any other computed key → undefined. */
function propertyName(member: Node): string | undefined {
  const property = member['property']
  if (nodeType(property) === 'Computed' && isNode(property)) return literalText(property['expression'])
  return identifierName(property)
}

const isComputed = (member: Node): boolean => nodeType(member['property']) === 'Computed'

/** `event.view` or `event?.view`, read off any object. */
function isEventView(node: unknown): boolean {
  let value = unwrap(node)
  if (nodeType(value) === 'OptionalChainingExpression' && isNode(value)) value = unwrap(value['base'])
  return nodeType(value) === 'MemberExpression' && isNode(value) && propertyName(value) === 'view'
}

function keyName(property: Node): string | undefined {
  const key = property['key']
  if (nodeType(key) === 'Computed' && isNode(key)) return literalText(key['expression'])
  const name = identifierName(key) ?? stringValue(key)
  // style={{ 'font-size': 15 }} is fontSize under another spelling.
  return name?.replace(/-([a-z])/g, (_, letter: string) => letter.toUpperCase())
}

/** `import.meta.env` */
const isImportMetaEnv = (node: unknown): boolean =>
  nodeType(node) === 'MemberExpression' &&
  isNode(node) &&
  nodeType(node['object']) === 'MetaProperty' &&
  identifierName(node['property']) === 'env'

const TEST_ENV_KEYS = /^(MODE|VITEST|TEST|NODE_ENV)$/

type Role = 'value' | 'member-object' | 'in-right' | 'reflect-target' | 'compared'

export function findAstViolations(
  path: string,
  content: string,
  rules: readonly AstRule[] = AST_RED_LINE_RULES,
): Violation[] {
  if (!isProductionScript(path)) return []
  const applicable = rules.filter((rule) => rule.appliesTo(path))
  const environmentGlobals = new Set([
    ...GLOBAL_OBJECTS,
    ...applicable.flatMap((rule) => [...(rule.freeGlobals ?? [])]),
  ])
  const { body, lineOf } = parseSource(content, path)
  const constants = constantsOf(body)
  /** Whether any class list the expression can produce draws a dot or hairline in a graphic tier. */
  const marksIn = (node: unknown): boolean => classLists(node, constants).some(drawsThinGraphicMark)
  const lines = content.split('\n')
  const violations: Violation[] = []
  const seen = new Set<string>()
  const report = (rule: string, node: Node): void => {
    const line = lineOf(node)
    const key = `${rule}:${line}`
    if (seen.has(key)) return
    seen.add(key)
    violations.push({ rule, path, line, text: (lines[line - 1] ?? '').trim() })
  }

  /** A global object as the code refers to it: free `window`, `window.navigator`, `document.defaultView`. */
  const isGlobalObject = (node: unknown, scope: Scope): boolean => {
    const value = unwrap(node)
    if (nodeType(value) === 'OptionalChainingExpression' && isNode(value)) return isGlobalObject(value['base'], scope)
    const name = identifierName(value)
    if (name !== undefined) return GLOBAL_OBJECTS.has(name) && !isDeclared(name, scope)
    if (nodeType(value) !== 'MemberExpression' || !isNode(value)) return false
    const property = propertyName(value) ?? ''
    // Every element leads back to the document (`el.ownerDocument`), and every document to its window
    // (`doc.defaultView`), whatever object they are read from.
    if (DOCUMENT_HOPS.has(property)) return true
    if (GLOBAL_HOPS.has(property) && isEventView(value['object'])) return true
    return isGlobalObject(value['object'], scope) && GLOBAL_HOPS.has(property)
  }
  /** A value read from the environment: rooted at a global object or a free environment global. */
  const fromEnvironment = (node: unknown, scope: Scope): boolean => {
    let current: unknown = unwrap(node)
    for (;;) {
      const type = nodeType(current)
      if (!isNode(current)) return false
      if (type === 'MemberExpression') current = current['object']
      else if (type === 'CallExpression') current = current['callee']
      else if (type === 'OptionalChainingExpression') current = current['base']
      else if (WRAPPERS.has(type ?? '')) current = current['expression']
      else break
    }
    const name = identifierName(current)
    return name !== undefined && environmentGlobals.has(name) && !isDeclared(name, scope)
  }
  const onGlobalProperty = (name: string | undefined, node: Node): void => {
    for (const rule of applicable)
      if (name !== undefined && rule.globalProperties?.has(name) === true) report(rule.id, node)
  }
  const onAnyProperty = (name: string | undefined, node: Node): void => {
    for (const rule of applicable)
      if (name !== undefined && rule.anyProperties?.has(name) === true) report(rule.id, node)
  }
  const onProbeText = (text: string | undefined, node: Node): void => {
    for (const rule of applicable) if (text !== undefined && rule.probeText?.test(text) === true) report(rule.id, node)
  }

  const visitComputedKey = (key: unknown, scope: Scope): void => {
    if (nodeType(key) === 'Computed' && isNode(key)) visit(key['expression'], scope, 'value')
  }

  const visit = (value: unknown, scope: Scope, role: Role): void => {
    if (Array.isArray(value)) {
      for (const item of value) visit(item, scope, 'value')
      return
    }
    if (!isNode(value)) return
    const type = nodeType(value) ?? ''
    // A runtime-looking ambient binding (`declare const process`). Module augmentation such as
    // `declare module '@tanstack/react-router'` is type-only and creates no name, so it is allowed.
    if (value['declare'] === true && /^(VariableDeclaration|FunctionDeclaration|ClassDeclaration)$/.test(type)) {
      report(STRUCTURAL.ambient, value)
    }
    if (TYPE_ONLY.test(type)) return
    const visitRest = (...skip: string[]): void => {
      for (const [key, child] of Object.entries(value)) {
        if (key !== 'span' && !skip.includes(key)) visit(child, scope, 'value')
      }
    }

    if (type === 'ImportDeclaration' || type === 'ExportAllDeclaration') return
    if (type === 'ExportNamedDeclaration') {
      // `export { a } from './x'` names another module; `export { a }` refers to local bindings.
      if (value['source'] !== null && value['source'] !== undefined) return
      const specifiers = value['specifiers']
      for (const specifier of Array.isArray(specifiers) ? specifiers.filter(isNode) : []) {
        visit(specifier['orig'], scope, 'value')
      }
      return
    }
    if (type === 'CatchClause') {
      const inner = catchScope(value, scope)
      visit(value['param'], inner, 'value')
      visit(value['body'], inner, 'value')
      return
    }
    if (type === 'SwitchStatement' && fromEnvironment(value['discriminant'], scope)) {
      const cases = value['cases']
      for (const switchCase of Array.isArray(cases) ? cases.filter(isNode) : [])
        onProbeText(literalText(switchCase['test']), switchCase)
    }
    const block = blockScope(value, scope)
    if (block !== undefined) {
      for (const [key, child] of Object.entries(value)) if (key !== 'span') visit(child, block, 'value')
      return
    }
    if (isFunctionLike(value) && !MEMBER_DEFINITIONS.has(type)) {
      const inner = functionScope(value, scope)
      for (const [key, child] of Object.entries(value)) {
        if (key !== 'span' && key !== 'identifier') visit(child, inner, 'value')
      }
      return
    }
    if (type === 'Identifier') {
      const name = identifierName(value)
      if (name === undefined || isDeclared(name, scope)) return
      for (const rule of applicable) if (rule.freeGlobals?.has(name) === true) report(rule.id, value)
      if (GLOBAL_OBJECTS.has(name) && role === 'value') report(STRUCTURAL.globalAlias, value)
      return
    }
    if (type === 'MemberExpression') {
      const name = propertyName(value)
      onAnyProperty(name, value)
      if (isGlobalObject(value['object'], scope)) {
        onGlobalProperty(name, value)
        if (isComputed(value) && name === undefined) report(STRUCTURAL.globalAlias, value)
      } else if (isEventView(value['object']) && !GENERIC_ON_VIEW.has(name ?? '')) {
        onGlobalProperty(name, value)
      }
      if (isImportMetaEnv(value['object']) && TEST_ENV_KEYS.test(name ?? '')) report('no-test-awareness', value)
      if (nodeType(value['object']) === 'MetaProperty' && name === 'vitest') report('no-test-awareness', value)
      visit(value['object'], scope, 'member-object')
      visitComputedKey(value['property'], scope)
      return
    }
    if (type === 'VariableDeclarator' && nodeType(value['id']) === 'ObjectPattern' && isNode(value['id'])) {
      const properties = value['id']['properties']
      const fromGlobal = isGlobalObject(value['init'], scope)
      if (fromGlobal) report(STRUCTURAL.globalAlias, value)
      for (const property of Array.isArray(properties) ? properties.filter(isNode) : []) {
        const key = keyName(property)
        if (fromGlobal) onGlobalProperty(key, property)
        if (isImportMetaEnv(value['init']) && TEST_ENV_KEYS.test(key ?? '')) report('no-test-awareness', property)
        if (nodeType(property) === 'KeyValuePatternProperty' || nodeType(property) === 'AssignmentPatternProperty') {
          visitComputedKey(property['key'], scope)
          visit(property['value'], scope, 'value')
        }
      }
      visit(value['init'], scope, fromGlobal ? 'member-object' : 'value')
      return
    }
    if (type === 'KeyValuePatternProperty' || type === 'AssignmentPatternProperty') {
      visitComputedKey(value['key'], scope)
      visit(value['value'], scope, 'value')
      return
    }
    if (type === 'BinaryExpression') {
      const operator = value['operator']
      if (operator === 'in') {
        if (isGlobalObject(value['right'], scope)) onGlobalProperty(literalText(value['left']), value)
        if (fromEnvironment(value['right'], scope)) onProbeText(literalText(value['left']), value)
        visit(value['left'], scope, 'value')
        visit(value['right'], scope, 'in-right')
        return
      }
      if (typeof operator === 'string' && COMPARISON.has(operator)) {
        if (fromEnvironment(value['left'], scope)) onProbeText(literalText(value['right']), value)
        if (fromEnvironment(value['right'], scope)) onProbeText(literalText(value['left']), value)
        // Comparing with a global object (`e.target === document`) reads nothing off it.
        visit(value['left'], scope, 'compared')
        visit(value['right'], scope, 'compared')
        return
      }
      visitRest()
      return
    }
    if (type === 'UnaryExpression' && value['operator'] === 'typeof') {
      visit(value['argument'], scope, 'compared') // `typeof window` reads nothing off the object either
      return
    }
    if (type === 'NewExpression' || type === 'CallExpression') {
      const callee = unwrap(value['callee'])
      const args = callArguments(value)
      const calleeName = identifierName(callee)
      const isFreeCallee = (name: string): boolean => calleeName === name && !isDeclared(name, scope)
      const isGlobalMember = (name: string): boolean =>
        nodeType(callee) === 'MemberExpression' &&
        isNode(callee) &&
        propertyName(callee) === name &&
        isGlobalObject(callee['object'], scope)
      if (isFreeCallee('Function') || isGlobalMember('Function')) report(STRUCTURAL.dynamicFunction, value)
      if (type === 'NewExpression' && (isFreeCallee('RegExp') || isGlobalMember('RegExp')))
        onProbeText(literalText(args[0]), value)
    }
    if (type === 'CallExpression') {
      const callee = value['callee']
      const args = callArguments(value)
      if (nodeType(callee) === 'Import' && literalText(args[0]) === undefined) report(STRUCTURAL.dynamicImport, value)
      if (CLASS_BUILDERS.has(identifierName(callee) ?? '') && marksIn(value)) report(STRUCTURAL.semanticLine, value)
      if (nodeType(callee) === 'MemberExpression' && isNode(callee)) {
        const method = propertyName(callee)
        const target = identifierName(callee['object'])
        if (method !== undefined && SEARCH_METHODS.has(method)) {
          if (fromEnvironment(callee['object'], scope)) for (const arg of args) onProbeText(literalText(arg), value)
          const regex = callee['object']
          if (
            nodeType(regex) === 'RegExpLiteral' &&
            isNode(regex) &&
            typeof regex['pattern'] === 'string' &&
            args.some((arg) => fromEnvironment(arg, scope))
          ) {
            onProbeText(regex['pattern'], value)
          }
        }
        if ((target === 'Reflect' || target === 'Object') && method !== undefined && REFLECTIVE.has(method)) {
          const name = literalText(args[1])
          onAnyProperty(name, value)
          if (isGlobalObject(args[0], scope)) {
            onGlobalProperty(name, value)
            if (name === undefined) report(STRUCTURAL.globalAlias, value)
          }
          visit(callee, scope, 'value')
          visit(args[0], scope, 'reflect-target')
          visit(args.slice(1), scope, 'value')
          return
        }
        if (method === 'setProperty' && literalPrefix(args[0])?.startsWith('--cg-') === true)
          report(STRUCTURAL.tokenWrite, value)
      }
      visitRest()
      return
    }
    if (type === 'KeyValueProperty') {
      const key = keyName(value)
      onAnyProperty(key, value)
      if (
        literalPrefix(
          nodeType(value['key']) === 'Computed' && isNode(value['key']) ? value['key']['expression'] : value['key'],
        )?.startsWith('--cg-') === true
      ) {
        report(STRUCTURAL.tokenWrite, value)
      }
      if (key !== undefined && COLOUR_KEYS.test(key) && namesAColour(literalText(value['value']) ?? ''))
        report(STRUCTURAL.namedColour, value)
      visitComputedKey(value['key'], scope)
      visit(value['value'], scope, 'value')
      return
    }
    if (MEMBER_DEFINITIONS.has(type)) {
      // A class member or method named `fetch` is a definition, not a use of the global.
      visitComputedKey(value['key'], scope)
      if (isFunctionLike(value)) {
        const inner = functionScope(value, scope)
        for (const [key, child] of Object.entries(value))
          if (key !== 'span' && key !== 'key') visit(child, inner, 'value')
      } else {
        visitRest('key')
      }
      return
    }
    if (type === 'JSXAttribute') {
      const name = identifierName(value['name'])
      onAnyProperty(name, value)
      const attributeValue = value['value']
      const text = literalText(attributeValue)
      if (name !== undefined && COLOUR_KEYS.test(name) && namesAColour(text ?? ''))
        report(STRUCTURAL.namedColour, value)
      if (name !== undefined && LINE_ATTRIBUTES.test(name) && GRAPHIC_TIER.test(text ?? ''))
        report(STRUCTURAL.semanticLine, value)
      if ((name === 'className' || name === 'class') && marksIn(attributeValue)) report(STRUCTURAL.semanticLine, value)
      if (name === 'style') {
        const expression = unwrap(attributeValue)
        if (nodeType(expression) !== 'ObjectExpression' || !isNode(expression)) {
          report(STRUCTURAL.inlineDesign, value) // only an object literal can be checked
        } else {
          const properties = expression['properties']
          for (const property of Array.isArray(properties) ? properties.filter(isNode) : []) {
            if (nodeType(property) !== 'KeyValueProperty' || DESIGN_STYLE_KEYS.test(keyName(property) ?? '')) {
              report(STRUCTURAL.inlineDesign, property)
            }
          }
        }
      }
      visit(attributeValue, scope, 'value')
      return
    }
    if (type === 'JSXOpeningElement' || type === 'JSXClosingElement') {
      visit(value['attributes'], scope, 'value') // the element name is a component or tag, not a global
      return
    }
    visitRest()
  }
  visit(body, moduleScope(body), 'value')

  if (/^src\/domains\/[^/]+\/api\/(?:queries|[a-z][a-z-]*-queries)\.ts$/.test(path)) {
    for (const node of queriesExportProblems(body)) report(STRUCTURAL.queriesExport, node)
  }
  return violations
}
