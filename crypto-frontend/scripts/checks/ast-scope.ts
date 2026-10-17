/**
 * Lexical scopes for the syntax-level red lines, so a name counts as local only where its declaration
 * is in reach: a parameter called `document` in one function does not hide the global `document`
 * elsewhere (B0-审查-4 应修-1), and neither does a `const window` inside one block (B0-审查-5 应修-2).
 *
 * Scopes follow the language: `var` belongs to the enclosing function (or module); `let`, `const`,
 * `class` and function declarations belong to the block they are written in — a block statement, a
 * function body, a `for` head, a `switch`, a class `static {}` block — and catch parameters to their
 * clause. Ambient `declare` statements create no binding.
 */
import { identifierName, isNode, nodeType, type Node } from '../lib/ast.ts'

export interface Scope {
  names: ReadonlySet<string>
  parent: Scope | undefined
}

export function isDeclared(name: string, scope: Scope | undefined): boolean {
  for (let current = scope; current !== undefined; current = current.parent) {
    if (current.names.has(name)) return true
  }
  return false
}

const FUNCTION_TYPES = new Set(['FunctionDeclaration', 'FunctionExpression', 'ArrowFunctionExpression'])

/** A node that opens a function scope: the three function forms, and method bodies (`{ params, body }`). */
export function isFunctionLike(node: Node): boolean {
  return FUNCTION_TYPES.has(nodeType(node) ?? '') || (Array.isArray(node['params']) && isNode(node['body']))
}

/** Binding names in a pattern: `a`, `{ a, b: c }`, `[d, ...e]`, `f = 1`, parameter wrappers. */
function patternNames(pattern: unknown, into: Set<string>): void {
  if (Array.isArray(pattern)) {
    for (const item of pattern) patternNames(item, into)
    return
  }
  if (!isNode(pattern)) return
  const name = identifierName(pattern)
  if (name !== undefined) {
    into.add(name)
    return
  }
  const type = nodeType(pattern)
  if (type === 'AssignmentPattern') patternNames(pattern['left'], into)
  else if (type === 'KeyValuePatternProperty') patternNames(pattern['value'], into)
  else if (type === 'AssignmentPatternProperty') patternNames(pattern['key'], into)
  else if (type === 'RestElement') patternNames(pattern['argument'], into)
  else if (type === 'Parameter') patternNames(pattern['pat'], into)
  else if (type === 'ObjectPattern') patternNames(pattern['properties'], into)
  else if (type === 'ArrayPattern') patternNames(pattern['elements'], into)
}

function declaratorNames(declaration: Node, into: Set<string>): void {
  const declarators = declaration['declarations']
  for (const declarator of Array.isArray(declarators) ? declarators.filter(isNode) : []) {
    patternNames(declarator['id'], into)
  }
}

/** `var` declarations anywhere in `body`, not crossing into nested functions. */
function varNames(body: unknown, into: Set<string>): void {
  const visit = (value: unknown): void => {
    if (Array.isArray(value)) {
      for (const item of value) visit(item)
      return
    }
    if (!isNode(value) || value['declare'] === true) return
    if (nodeType(value) === 'VariableDeclaration' && value['kind'] === 'var') declaratorNames(value, into)
    if (isFunctionLike(value)) return
    for (const [key, child] of Object.entries(value)) if (key !== 'span') visit(child)
  }
  visit(body)
}

/** Block-scoped declarations written directly in a statement list (not in nested blocks). */
function lexicalNames(statements: unknown, into: Set<string>): void {
  for (const statement of Array.isArray(statements) ? statements.filter(isNode) : []) {
    const inner = nodeType(statement) === 'ExportDeclaration' ? statement['declaration'] : statement
    if (!isNode(inner) || inner['declare'] === true) continue
    const type = nodeType(inner)
    if (type === 'VariableDeclaration' && inner['kind'] !== 'var') declaratorNames(inner, into)
    if (type === 'FunctionDeclaration' || type === 'ClassDeclaration') patternNames(inner['identifier'], into)
    if (type === 'ImportDeclaration') {
      const specifiers = inner['specifiers']
      for (const specifier of Array.isArray(specifiers) ? specifiers.filter(isNode) : []) {
        patternNames(specifier['local'], into)
      }
    }
  }
}

export function moduleScope(body: Node[]): Scope {
  const names = new Set<string>()
  lexicalNames(body, names)
  varNames(body, names)
  return { names, parent: undefined }
}

/** Parameters, the function's own name and its `var`s; the body's block scope holds the rest. */
export function functionScope(fn: Node, parent: Scope): Scope {
  const names = new Set<string>()
  patternNames(fn['params'], names)
  if (nodeType(fn) === 'FunctionExpression') patternNames(fn['identifier'], names)
  if (isNode(fn['param'])) patternNames(fn['param'], names) // a setter's parameter
  varNames(fn['body'], names)
  return { names, parent }
}

export function catchScope(clause: Node, parent: Scope): Scope {
  const names = new Set<string>()
  patternNames(clause['param'], names)
  return { names, parent }
}

const BLOCK_TYPES = new Set(['BlockStatement', 'FunctionBody', 'StaticBlock'])
const LOOP_TYPES = new Set(['ForStatement', 'ForInStatement', 'ForOfStatement'])

/** The block scope a node opens, if it opens one: blocks, bodies, `for` heads, `switch`. */
export function blockScope(node: Node, parent: Scope): Scope | undefined {
  const type = nodeType(node) ?? ''
  const names = new Set<string>()
  if (BLOCK_TYPES.has(type)) {
    const statements = type === 'StaticBlock' && isNode(node['body']) ? node['body']['stmts'] : node['stmts']
    lexicalNames(statements, names)
  } else if (LOOP_TYPES.has(type)) {
    const head = type === 'ForStatement' ? node['init'] : node['left']
    if (isNode(head) && nodeType(head) === 'VariableDeclaration' && head['kind'] !== 'var') declaratorNames(head, names)
  } else if (type === 'SwitchStatement') {
    const cases = node['cases']
    for (const switchCase of Array.isArray(cases) ? cases.filter(isNode) : [])
      lexicalNames(switchCase['consequent'], names)
  } else {
    return undefined
  }
  return { names, parent }
}
