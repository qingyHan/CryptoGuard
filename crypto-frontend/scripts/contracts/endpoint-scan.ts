/**
 * Endpoint extraction shared by the baseline extractor and the coverage check.
 * Paths are normalised so that every path parameter, whatever its name or syntax
 * (`${alertId}` in the Vue baseline, `{alertId}` in endpoint declarations), becomes `{}`.
 */

import { posix } from 'node:path'

import { z } from 'zod'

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
import { endOf, group } from '../lib/regex.ts'

export const endpointRefSchema = z.object({ method: z.string(), path: z.string() })
export type EndpointRef = z.infer<typeof endpointRefSchema>

export interface LocatedEndpoint extends EndpointRef {
  source: string
}

const HTTP_METHODS = new Set(['GET', 'POST', 'PUT', 'PATCH', 'DELETE'])

export function normalisePath(raw: string): string {
  const queryStart = raw.indexOf('?')
  const withoutQuery = queryStart === -1 ? raw : raw.slice(0, queryStart)
  const withoutBase = withoutQuery.replace(/^\$\{[^}]*\}/, '')
  return withoutBase
    .replace(/\$\{[^}]*\}/g, '{}')
    .replace(/\{[^}]*\}/g, '{}')
    .replace(/\/+$/, '')
}

export const endpointKey = (endpoint: EndpointRef): string => `${endpoint.method} ${endpoint.path}`

/** Vue baseline style: request({ url: '/alerts', method: 'get' }) and fetch(`${base}/x`, { method: 'POST' }). */
export function scanBaselineSource(source: string, content: string): LocatedEndpoint[] {
  const found: LocatedEndpoint[] = []
  const methodAfter = (offset: number): string | undefined => {
    const match = /method:\s*['"](\w+)['"]/.exec(content.slice(offset, offset + 250))
    return match === null ? undefined : group(match, 1).toUpperCase()
  }
  for (const match of content.matchAll(/url:\s*([`'"])(.+?)\1/g)) {
    const method = methodAfter(endOf(match))
    if (method !== undefined) found.push({ method, path: normalisePath(group(match, 2)), source })
  }
  for (const match of content.matchAll(/fetch\(\s*`([^`]+)`/g)) {
    const method = methodAfter(endOf(match)) ?? 'GET'
    found.push({ method, path: normalisePath(group(match, 1)), source })
  }
  return found.filter((endpoint) => HTTP_METHODS.has(endpoint.method) && endpoint.path.startsWith('/'))
}

interface UnreadableDeclaration {
  source: string
  line: number
  text: string
}

export interface DeclarationScan {
  endpoints: LocatedEndpoint[]
  /** endpoint(...) calls the gate cannot read; each one fails the gate rather than being skipped. */
  unreadable: UnreadableDeclaration[]
}

/** Where `endpoint` is defined; imports from anywhere else are unrelated functions of the same name. */
const HTTP_MODULE = 'src/shared/lib/http'

/** Whether an import specifier in `file` points at the HTTP module (alias `@/…` or a relative path). */
export function isHttpModule(specifier: string, file: string): boolean {
  const target = specifier.startsWith('@/')
    ? `src/${specifier.slice(2)}`
    : specifier.startsWith('.')
      ? posix.normalize(posix.join(posix.dirname(file), specifier))
      : specifier
  return target === HTTP_MODULE || target.startsWith(`${HTTP_MODULE}/`)
}

/**
 * The names under which a file can call the HTTP module's `endpoint`: a named import, renamed
 * (`import { endpoint as ep }`) or not, local aliases of it (`const ep = endpoint`) and namespace
 * imports (`import * as http from '@/shared/lib/http'` → `http.endpoint`). Only imports from
 * src/shared/lib/http count, so any other identifier called `endpoint` is ordinary code (B0-审查-3 应修-5).
 */
function endpointBindings(body: Node[], file: string): { names: Set<string>; namespaces: Set<string> } {
  const names = new Set<string>()
  const namespaces = new Set<string>()
  for (const statement of body) {
    if (nodeType(statement) !== 'ImportDeclaration') continue
    const from = isNode(statement['source']) ? statement['source']['value'] : undefined
    if (typeof from !== 'string' || !isHttpModule(from, file)) continue
    const specifiers = statement['specifiers']
    for (const specifier of Array.isArray(specifiers) ? specifiers.filter(isNode) : []) {
      const local = identifierName(specifier['local'])
      if (local === undefined) continue
      if (nodeType(specifier) === 'ImportNamespaceSpecifier') namespaces.add(local)
      const imported = identifierName(specifier['imported']) ?? local
      if (nodeType(specifier) === 'ImportSpecifier' && imported === 'endpoint') names.add(local)
    }
  }
  let grew = true
  while (grew) {
    grew = false
    walk(body, (node) => {
      if (nodeType(node) !== 'VariableDeclarator') return
      const id = identifierName(node['id'])
      if (id !== undefined && !names.has(id) && refersToEndpoint(node['init'], names, namespaces)) {
        names.add(id)
        grew = true
      }
    })
  }
  return { names, namespaces }
}

function refersToEndpoint(node: unknown, names: Set<string>, namespaces: Set<string>): boolean {
  const name = identifierName(node)
  if (name !== undefined) return names.has(name)
  if (nodeType(node) !== 'MemberExpression' || !isNode(node)) return false
  const object = identifierName(node['object'])
  return object !== undefined && namespaces.has(object) && identifierName(node['property']) === 'endpoint'
}

/**
 * Rebuild style: endpoint('GET', '/alerts/{alertId}') in src/domains/<domain>/api/endpoints.ts.
 * Only the literal form is readable: an upper-case method and a path written as one string literal
 * whose parameters are {name}. Template literals, constants, concatenation, lower-case methods and
 * any indirect use of `endpoint` (passing it around, spreading arguments) are reported, not skipped.
 * The file is parsed, so a declaration inside a comment never counts.
 */
export function scanDeclaredEndpoints(source: string, content: string): DeclarationScan {
  const { body, lineOf } = parseSource(content, source)
  const lines = content.split('\n')
  const { names, namespaces } = endpointBindings(body, source)
  const endpoints: LocatedEndpoint[] = []
  const unreadable: UnreadableDeclaration[] = []
  const report = (node: Node): void => {
    const line = lineOf(node)
    unreadable.push({ source, line, text: (lines[line - 1] ?? '').trim() })
  }
  // Identifiers that are legitimately `endpoint`: import specifiers, alias declarations and callees.
  const accounted = new Set<Node>()
  // An alias is only readable inside the file that makes it: exported, it would let another module
  // declare endpoints under a name this scan does not know (B0-审查-4 应修-5).
  const exportedDeclarators = new Set<Node>()
  for (const statement of body) {
    const declaration = statement['declaration']
    if (nodeType(statement) !== 'ExportDeclaration' || !isNode(declaration)) continue
    const declarators = declaration['declarations']
    for (const declarator of Array.isArray(declarators) ? declarators.filter(isNode) : []) {
      exportedDeclarators.add(declarator)
    }
  }
  walk(body, (node) => {
    const type = nodeType(node)
    if (type === 'ImportDeclaration') {
      walk(node['specifiers'], (inner) => {
        accounted.add(inner)
      })
      return false
    }
    if (type === 'ExportAllDeclaration') {
      // `export * from '@/shared/lib/http'` re-exports `endpoint` under every importer's nose.
      const from = isNode(node['source']) ? node['source']['value'] : undefined
      if (typeof from === 'string' && isHttpModule(from, source)) report(node)
      return false
    }
    if (type === 'ExportNamedDeclaration') {
      const from = isNode(node['source']) ? node['source']['value'] : undefined
      const specifiers = node['specifiers']
      for (const specifier of Array.isArray(specifiers) ? specifiers.filter(isNode) : []) {
        const orig = identifierName(specifier['orig'])
        const exportsEndpoint =
          typeof from === 'string'
            ? isHttpModule(from, source) && orig === 'endpoint'
            : names.has(orig ?? '') || namespaces.has(orig ?? '')
        if (exportsEndpoint || (typeof from === 'string' && isHttpModule(from, source) && orig === undefined)) {
          report(specifier)
        }
        walk(specifier, (inner) => {
          accounted.add(inner)
        })
      }
      return false
    }
    if (type === 'CallExpression' && nodeType(node['callee']) === 'Import') {
      // `await import('@/shared/lib/http')` hands out `endpoint` under no name the scan can follow.
      const [specifier] = callArguments(node)
      const target = stringValue(specifier)
      if (target !== undefined && isHttpModule(target, source)) report(node)
      return true
    }
    if (type === 'VariableDeclarator' && refersToEndpoint(node['init'], names, namespaces)) {
      if (exportedDeclarators.has(node)) report(node)
      walk([node['id'], node['init']], (inner) => {
        accounted.add(inner)
      })
      return false
    }
    if (type !== 'CallExpression' || !refersToEndpoint(node['callee'], names, namespaces)) return true
    walk(node['callee'], (inner) => {
      accounted.add(inner)
    })
    const args = node['arguments']
    const hasSpread = Array.isArray(args) && args.some((arg: unknown) => isNode(arg) && isNode(arg['spread']))
    const [methodNode, pathNode] = callArguments(node)
    const method = stringValue(methodNode)
    const path = stringValue(pathNode)
    if (hasSpread || method === undefined || !HTTP_METHODS.has(method) || path?.startsWith('/') !== true) {
      report(node)
    } else {
      endpoints.push({ method, path: normalisePath(path), source })
    }
    return true
  })
  walk(body, (node) => {
    if (accounted.has(node)) return true
    const type = nodeType(node)
    if (type === 'MemberExpression') {
      // `http['endpoint']` or `http[key]` on the namespace: the declaration cannot be read statically.
      const isComputedOnNamespace =
        nodeType(node['property']) === 'Computed' && namespaces.has(identifierName(node['object']) ?? '')
      if (refersToEndpoint(node, names, namespaces) || isComputedOnNamespace) {
        report(node)
        return false
      }
      // `api.endpoint` on anything but a namespace import is an unrelated property, and `http.send` is
      // an ordinary use of the namespace.
      if (isNode(node['property'])) accounted.add(node['property'])
      if (isNode(node['object']) && namespaces.has(identifierName(node['object']) ?? '')) accounted.add(node['object'])
      return true
    }
    if (type === 'KeyValueProperty' && isNode(node['key'])) accounted.add(node['key'])
    const name = identifierName(node)
    // The namespace itself used as a value (destructured, aliased, passed on, exported) hands out
    // `endpoint` under a name this scan cannot follow (B0-审查-5 应修-4).
    if (name !== undefined && (names.has(name) || namespaces.has(name))) report(node)
    return true
  })
  return { endpoints, unreadable: unreadable.toSorted((a, b) => a.line - b.line) }
}
