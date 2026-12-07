/**
 * A domain's query-option entries (api/queries.ts and api/*-queries.ts) are reached through index.ts. Their
 * exports are therefore a whitelist, not a blacklist of leaks:
 *  - a call to TanStack Query's `queryOptions` / `mutationOptions` / `infiniteQueryOptions`;
 *  - a function whose every return value is allowed;
 *  - an object literal whose every member is allowed (the usual `alertQueries = { list: …, detail: … }`);
 *  - data: literals, `undefined`, and arrays, objects, templates and operators built from data — query
 *    keys such as `['alerts', filter?.level ?? 'all'] as const` or `[...alertKeys.lists(), { filters }]`.
 * Inside data, a name is allowed only if it is a parameter of an enclosing function or a module
 * constant that is itself data or an allowed export. An import, a `let`/`var`, a local declared in a
 * function body, a constant that merely aliases an import, and a parameter whose default value is not
 * data (`(client = send) => client`) are not. The configuration passed to a factory may use imports
 * freely (`queryFn: () => send(...)` is the point), except `meta`, which TanStack hands to every
 * consumer of the query and so must be data.
 */
import { callArguments, identifierName, isNode, nodeType, stringValue, type Node } from '../lib/ast.ts'

const FACTORIES = new Set(['queryOptions', 'mutationOptions', 'infiniteQueryOptions'])
const WRAPPERS = new Set(['TsAsExpression', 'TsSatisfiesExpression', 'TsConstAssertion', 'ParenthesisExpression'])
const LITERALS = new Set(['StringLiteral', 'NumericLiteral', 'BooleanLiteral', 'NullLiteral', 'BigIntLiteral'])
const FUNCTIONS = new Set(['ArrowFunctionExpression', 'FunctionExpression', 'FunctionDeclaration'])
const CONVERSIONS = new Set(['String', 'Number', 'Boolean'])
const DECLARATIONS = new Set(['VariableDeclarator', 'FunctionDeclaration', 'ClassDeclaration'])

/** Names in scope inside a function: true for data, false for a name that is not data (and hides any outer one). */
type Names = ReadonlyMap<string, boolean>

/** A key known before run time: `meta`, `'meta'`, `['meta']`, `` [`meta`] ``. */
function keyText(key: unknown): string | undefined {
  const value = nodeType(key) === 'Computed' && isNode(key) ? unwrap(key['expression']) : key
  if (nodeType(value) === 'TemplateLiteral' && isNode(value) && list(value['expressions']).length === 0) {
    const first = list(value['quasis'])[0]
    return isNode(first) && typeof first['cooked'] === 'string' ? first['cooked'] : undefined
  }
  return nodeType(key) === 'Computed' ? stringValue(value) : (identifierName(value) ?? stringValue(value))
}

function unwrap(node: unknown): unknown {
  let current: unknown = node
  while (WRAPPERS.has(nodeType(current) ?? '') && isNode(current)) current = current['expression']
  return current
}

const list = (value: unknown): unknown[] => (Array.isArray(value) ? value : [])

/** Problems: the export statements or declarators that are not on the whitelist. */
export function queriesExportProblems(body: Node[]): Node[] {
  const factories = new Set<string>()
  for (const statement of body) {
    if (nodeType(statement) !== 'ImportDeclaration') continue
    const from = isNode(statement['source']) ? statement['source']['value'] : undefined
    for (const specifier of list(statement['specifiers']).filter(isNode)) {
      const local = identifierName(specifier['local'])
      const name = identifierName(specifier['imported']) ?? local
      if (local !== undefined && from === '@tanstack/react-query' && FACTORIES.has(name ?? '')) factories.add(local)
    }
  }

  // Module constants (exported or not), considered safe until shown otherwise: a greatest fixpoint, so
  // a key factory may refer to itself (`lists: () => [...alertKeys.all, 'list']`).
  const constants = new Map<string, unknown>()
  for (const statement of body) {
    const declaration = nodeType(statement) === 'ExportDeclaration' ? statement['declaration'] : statement
    if (!isNode(declaration) || nodeType(declaration) !== 'VariableDeclaration' || declaration['kind'] !== 'const') {
      continue
    }
    for (const declarator of list(declaration['declarations']).filter(isNode)) {
      const name = identifierName(declarator['id'])
      if (name !== undefined) constants.set(name, declarator['init'])
    }
  }
  const safe = new Set(constants.keys())
  const imported = new Set(
    body
      .filter((statement) => nodeType(statement) === 'ImportDeclaration')
      .flatMap((statement) => list(statement['specifiers']).filter(isNode))
      .map((specifier) => identifierName(specifier['local'])),
  )

  /** `String(n)`, `Number(x)`, `Boolean(f)` of data: the built-in conversions, when nothing redefines them. */
  const isConversion = (call: Node, names: Names): boolean => {
    const callee = identifierName(unwrap(call['callee']))
    if (callee === undefined || !CONVERSIONS.has(callee)) return false
    if (names.has(callee) || constants.has(callee) || imported.has(callee)) return false
    return callArguments(call).every((arg) => isData(arg, names))
  }

  const isDataName = (name: string, names: Names): boolean =>
    names.get(name) ?? (safe.has(name) || (name === 'undefined' && !constants.has(name) && !imported.has(name)))

  /**
   * Records the names a binding pattern declares (`a`, `{ a, b: [c] }`, `...d`) as data or not. A name
   * whose default value is not data is not data either: `(client = send) => client`.
   */
  const bind = (names: Map<string, boolean>, pattern: unknown, isDataBinding: boolean): void => {
    if (!isNode(pattern)) return
    switch (nodeType(pattern) ?? '') {
      case 'Identifier':
        names.set(identifierName(pattern) ?? '', isDataBinding)
        return
      case 'Parameter':
        bind(names, pattern['pat'], isDataBinding)
        return
      case 'AssignmentPattern':
        bind(names, pattern['left'], isDataBinding && isData(pattern['right'], names))
        return
      case 'RestElement':
        bind(names, pattern['argument'], isDataBinding)
        return
      case 'ArrayPattern':
        for (const element of list(pattern['elements'])) bind(names, element, isDataBinding)
        return
      case 'ObjectPattern':
        for (const property of list(pattern['properties']).filter(isNode)) {
          const fallback = property['value']
          if (nodeType(property) === 'AssignmentPatternProperty') {
            bind(names, property['key'], isDataBinding && (!isNode(fallback) || isData(fallback, names)))
          } else {
            bind(
              names,
              nodeType(property) === 'KeyValuePatternProperty' ? fallback : property['argument'],
              isDataBinding,
            )
          }
        }
        return
      default:
    }
  }

  /**
   * A call to an imported factory whose `meta`, if given, is data. The configuration may be written in
   * place or held in a module constant; one that cannot be read through (a spread, a key computed at
   * run time, a parameter) could hide a `meta`, so it does not count.
   */
  const isFactoryCall = (node: unknown, names: Names): boolean => {
    const value = unwrap(node)
    if (nodeType(value) !== 'CallExpression' || !isNode(value)) return false
    if (!factories.has(identifierName(value['callee']) ?? '')) return false
    let config = unwrap(callArguments(value)[0])
    const constant = identifierName(config)
    if (constant !== undefined && constants.has(constant)) config = unwrap(constants.get(constant))
    if (nodeType(config) !== 'ObjectExpression' || !isNode(config)) return false
    return list(config['properties']).every((property) => {
      if (!isNode(property)) return false
      const type = nodeType(property)
      if (type === 'Identifier') return identifierName(property) !== 'meta' || isData(property, names)
      if (type !== 'KeyValueProperty' && type !== 'MethodProperty') return false // spreads, accessors
      const key = keyText(property['key'])
      if (key === undefined) return false
      return key !== 'meta' || (type === 'KeyValueProperty' && isData(property['value'], names))
    })
  }
  /** A name, member chain or call rooted at a parameter or a safe constant: `filter?.level`, `keys.lists()`. */
  const isLocalReference = (node: unknown, names: Names): boolean => {
    let current: unknown = unwrap(node)
    for (;;) {
      const type = nodeType(current)
      if (!isNode(current)) return false
      if (type === 'OptionalChainingExpression') {
        current = unwrap(current['base'])
      } else if (type === 'MemberExpression') {
        if (nodeType(current['property']) === 'Computed') return false
        current = unwrap(current['object'])
      } else if (type === 'CallExpression') {
        let callee = unwrap(current['callee'])
        if (nodeType(callee) === 'OptionalChainingExpression' && isNode(callee)) callee = unwrap(callee['base'])
        if (nodeType(callee) !== 'MemberExpression') return false
        current = callee // a sibling key factory: `alertKeys.lists()`
      } else {
        break
      }
    }
    const name = identifierName(current)
    return name !== undefined && isDataName(name, names)
  }
  const isDataProperty = (property: unknown, names: Names): boolean => {
    if (!isNode(property)) return false
    switch (nodeType(property) ?? '') {
      case 'Identifier': // shorthand `{ filters }`
        return isData(property, names)
      case 'SpreadElement':
        return isData(property['arguments'], names)
      case 'KeyValueProperty': {
        const key = property['key']
        const computed = nodeType(key) === 'Computed' && isNode(key) ? key['expression'] : undefined
        return (computed === undefined || isData(computed, names)) && isData(property['value'], names)
      }
      default:
        return false // methods and accessors are code, not data
    }
  }
  const isData = (node: unknown, names: Names): boolean => {
    const value = unwrap(node)
    const type = nodeType(value) ?? ''
    if (LITERALS.has(type)) return true
    if (!isNode(value)) return false
    switch (type) {
      case 'Identifier':
      case 'MemberExpression':
      case 'OptionalChainingExpression':
        return isLocalReference(value, names)
      case 'CallExpression':
        if (isConversion(value, names)) return true
        return !isFactoryCall(value, names) && isLocalReference(value, names)
      case 'UnaryExpression':
        return value['operator'] !== 'delete' && isData(value['argument'], names)
      case 'BinaryExpression':
        return isData(value['left'], names) && isData(value['right'], names)
      case 'ConditionalExpression':
        return ['test', 'consequent', 'alternate'].every((key) => isData(value[key], names))
      case 'TemplateLiteral':
        return list(value['expressions']).every((expression) => isData(expression, names))
      case 'ArrayExpression':
        // A hole (`[a, , b]`) is undefined, which is data; a spread element is checked like any other.
        return list(value['elements']).every(
          (element) => element === null || (isNode(element) && isData(element['expression'], names)),
        )
      case 'ObjectExpression':
        return list(value['properties']).every((property) => isDataProperty(property, names))
      default:
        return false
    }
  }
  const returnsAllowed = (fn: Node, outer: Names): boolean => {
    const names = new Map(outer)
    for (const parameter of list(fn['params'])) bind(names, parameter, true)
    const bodyNode = fn['body']
    // An arrow function may return an expression; other bodies are BlockStatement or SWC's FunctionBody.
    if (nodeType(bodyNode) !== 'BlockStatement' && nodeType(bodyNode) !== 'FunctionBody') {
      return isAllowed(bodyNode, names)
    }
    const returns: unknown[] = []
    const collect = (value: unknown): void => {
      if (Array.isArray(value)) {
        for (const item of value) collect(item)
        return
      }
      if (!isNode(value)) return
      const type = nodeType(value) ?? ''
      if (type === 'ReturnStatement') returns.push(value['argument'])
      // A local of the body is not data, and it hides any module constant of the same name.
      if (DECLARATIONS.has(type)) {
        bind(names, type === 'VariableDeclarator' ? value['id'] : value['identifier'], false)
      }
      if (FUNCTIONS.has(type)) return
      for (const [key, child] of Object.entries(value)) if (key !== 'span') collect(child)
    }
    collect(bodyNode)
    return returns.length > 0 && returns.every((argument) => isAllowed(argument, names))
  }
  const isAllowed = (node: unknown, names: Names): boolean => {
    const value = unwrap(node)
    if (isFactoryCall(value, names) || isData(value, names)) return true
    const type = nodeType(value) ?? ''
    if (!isNode(value)) return false
    if (type === 'ArrowFunctionExpression' || type === 'FunctionExpression') return returnsAllowed(value, names)
    if (type === 'ObjectExpression') {
      return list(value['properties']).every((property) => {
        if (!isNode(property)) return false
        if (nodeType(property) === 'KeyValueProperty') return isAllowed(property['value'], names)
        if (nodeType(property) === 'MethodProperty') return returnsAllowed(property, names)
        return false // a shorthand or spread that is not data (`{ send }`), getters, setters
      })
    }
    return false
  }

  const none: Names = new Map()
  for (let changed = true; changed;) {
    changed = false
    for (const name of safe) {
      if (!isAllowed(constants.get(name), none)) {
        safe.delete(name)
        changed = true
      }
    }
  }

  const problems: Node[] = []
  for (const statement of body) {
    const type = nodeType(statement) ?? ''
    if (type === 'ExportNamedDeclaration' || type === 'ExportAllDeclaration' || type.startsWith('ExportDefault')) {
      problems.push(statement)
      continue
    }
    if (type !== 'ExportDeclaration') continue
    const declaration = statement['declaration']
    if (!isNode(declaration)) continue
    const declarationType = nodeType(declaration) ?? ''
    if (declarationType === 'VariableDeclaration') {
      for (const declarator of list(declaration['declarations']).filter(isNode)) {
        const name = identifierName(declarator['id'])
        if (declaration['kind'] !== 'const' || name === undefined || !safe.has(name)) problems.push(declarator)
      }
    } else if (declarationType === 'FunctionDeclaration') {
      if (!returnsAllowed(declaration, none)) problems.push(statement)
    } else {
      problems.push(statement) // classes, types, interfaces, enums
    }
  }
  return problems
}
