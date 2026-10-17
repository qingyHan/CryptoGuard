/**
 * api/queries.ts is the only file of a domain's api/ that pages may reach (through index.ts). Its
 * exports are therefore a whitelist (B0-审查-4 应修-4), not a blacklist of leaks:
 *  - a call to TanStack Query's `queryOptions` / `mutationOptions` / `infiniteQueryOptions`;
 *  - a function whose every return value is allowed;
 *  - an object literal whose every member is allowed (the usual `alertQueries = { list: …, detail: … }`);
 *  - data: literals, and arrays/objects of data — query keys such as `['alerts', filter.level] as const`
 *    or `[...alertKeys.all, 'list']`.
 * Inside data, a name is allowed only if it is a parameter of the enclosing function or a module
 * constant that is itself data or an allowed export; an import, a `let`/`var`, or a constant that merely
 * aliases an import is not (B0-审查-5 应修-3). The configuration passed to a factory may use imports
 * freely: `queryFn: () => send(...)` is the point.
 */
import { identifierName, isNode, nodeType, type Node } from '../lib/ast.ts'

const FACTORIES = new Set(['queryOptions', 'mutationOptions', 'infiniteQueryOptions'])
const WRAPPERS = new Set(['TsAsExpression', 'TsSatisfiesExpression', 'TsConstAssertion', 'ParenthesisExpression'])
const LITERALS = new Set(['StringLiteral', 'NumericLiteral', 'BooleanLiteral', 'NullLiteral', 'BigIntLiteral'])
const FUNCTIONS = new Set(['ArrowFunctionExpression', 'FunctionExpression', 'FunctionDeclaration'])

function unwrap(node: unknown): unknown {
  let current: unknown = node
  while (WRAPPERS.has(nodeType(current) ?? '') && isNode(current)) current = current['expression']
  return current
}

function paramNames(fn: Node): Set<string> {
  const names = new Set<string>()
  const collect = (pattern: unknown): void => {
    if (Array.isArray(pattern)) {
      for (const item of pattern) collect(item)
      return
    }
    if (!isNode(pattern)) return
    const name = identifierName(pattern)
    if (name !== undefined) names.add(name)
    else for (const key of ['pat', 'left', 'value', 'argument', 'properties', 'elements', 'key']) collect(pattern[key])
  }
  collect(fn['params'])
  return names
}

/** Problems: the export statements or declarators that are not on the whitelist. */
export function queriesExportProblems(body: Node[]): Node[] {
  const factories = new Set<string>()
  for (const statement of body) {
    if (nodeType(statement) !== 'ImportDeclaration') continue
    const from = isNode(statement['source']) ? statement['source']['value'] : undefined
    const specifiers = statement['specifiers']
    for (const specifier of Array.isArray(specifiers) ? specifiers.filter(isNode) : []) {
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
    const declarators = declaration['declarations']
    for (const declarator of Array.isArray(declarators) ? declarators.filter(isNode) : []) {
      const name = identifierName(declarator['id'])
      if (name !== undefined) constants.set(name, declarator['init'])
    }
  }
  const safe = new Set(constants.keys())

  const isFactoryCall = (node: unknown): boolean => {
    const value = unwrap(node)
    return nodeType(value) === 'CallExpression' && isNode(value) && factories.has(identifierName(value['callee']) ?? '')
  }
  /** A name, member chain or call rooted at a parameter or a safe constant: `filter.level`, `keys.lists()`. */
  const isLocalReference = (node: unknown, params: ReadonlySet<string>): boolean => {
    let current: unknown = unwrap(node)
    for (;;) {
      const type = nodeType(current)
      if (!isNode(current)) return false
      if (type === 'MemberExpression') {
        if (nodeType(current['property']) === 'Computed') return false
        current = unwrap(current['object'])
      } else if (type === 'CallExpression' && nodeType(current['callee']) === 'MemberExpression') {
        current = unwrap(current['callee']) // a sibling key factory: `alertKeys.lists()`
      } else {
        break
      }
    }
    const name = identifierName(current)
    return name !== undefined && (params.has(name) || safe.has(name))
  }
  const isData = (node: unknown, params: ReadonlySet<string>): boolean => {
    const value = unwrap(node)
    const type = nodeType(value) ?? ''
    if (LITERALS.has(type)) return true
    if (type === 'Identifier' || type === 'MemberExpression') return isLocalReference(value, params)
    if (!isNode(value)) return false
    if (type === 'CallExpression') return !isFactoryCall(value) && isLocalReference(value, params)
    if (type === 'UnaryExpression') return value['operator'] === '-' && nodeType(value['argument']) === 'NumericLiteral'
    if (type === 'TemplateLiteral') {
      const expressions = value['expressions']
      return (Array.isArray(expressions) ? expressions : []).every((expression: unknown) => isData(expression, params))
    }
    if (type === 'ArrayExpression') {
      const elements = value['elements']
      return (Array.isArray(elements) ? elements : []).every(
        (element: unknown) => isNode(element) && isData(element['expression'], params),
      )
    }
    if (type === 'ObjectExpression') {
      const properties = value['properties']
      return (Array.isArray(properties) ? properties : []).every(
        (property: unknown) =>
          nodeType(property) === 'KeyValueProperty' && isNode(property) && isData(property['value'], params),
      )
    }
    return false
  }
  const returnsAllowed = (fn: Node, outer: ReadonlySet<string>): boolean => {
    const params = new Set([...outer, ...paramNames(fn)])
    const bodyNode = fn['body']
    // An arrow function may return an expression; other bodies are BlockStatement or SWC's FunctionBody.
    if (nodeType(bodyNode) !== 'BlockStatement' && nodeType(bodyNode) !== 'FunctionBody') {
      return isAllowed(bodyNode, params)
    }
    const returns: unknown[] = []
    const collect = (value: unknown): void => {
      if (Array.isArray(value)) {
        for (const item of value) collect(item)
        return
      }
      if (!isNode(value)) return
      if (nodeType(value) === 'ReturnStatement') returns.push(value['argument'])
      if (FUNCTIONS.has(nodeType(value) ?? '')) return
      for (const [key, child] of Object.entries(value)) if (key !== 'span') collect(child)
    }
    collect(bodyNode)
    return returns.length > 0 && returns.every((argument) => isAllowed(argument, params))
  }
  const isAllowed = (node: unknown, params: ReadonlySet<string>): boolean => {
    const value = unwrap(node)
    if (isFactoryCall(value) || isData(value, params)) return true
    const type = nodeType(value) ?? ''
    if (!isNode(value)) return false
    if (type === 'ArrowFunctionExpression' || type === 'FunctionExpression') return returnsAllowed(value, params)
    if (type === 'ObjectExpression') {
      const properties = value['properties']
      return (Array.isArray(properties) ? properties : []).every((property: unknown) => {
        if (!isNode(property)) return false
        if (nodeType(property) === 'KeyValueProperty') return isAllowed(property['value'], params)
        if (nodeType(property) === 'MethodProperty') return returnsAllowed(property, params)
        return false // shorthand `{ send }`, spreads, getters
      })
    }
    return false
  }

  const none = new Set<string>()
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
      const declarators = declaration['declarations']
      for (const declarator of Array.isArray(declarators) ? declarators.filter(isNode) : []) {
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
