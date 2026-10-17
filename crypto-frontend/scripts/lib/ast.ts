/**
 * Thin helpers over SWC's TypeScript parser for the checks that must see syntax rather than text:
 * comments are not nodes, so a commented-out call can never count, and `el['innerHTML']` is the
 * same string literal however it is spelled across lines.
 */
import { parseSync } from '@swc/core'

export type Node = Record<string, unknown>

export function isNode(value: unknown): value is Node {
  return typeof value === 'object' && value !== null
}

export interface ParsedSource {
  body: Node[]
  /** 1-based line of a node in the original source. */
  lineOf: (node: Node) => number
}

// SWC spans are UTF-8 byte offsets that keep growing across parses, and the module span starts at
// its first token. A leading sentinel token pins that start to byte 0 of the text we parse.
const SENTINEL = '0;\n'

export function parseSource(source: string, path = 'source.ts'): ParsedSource {
  const text = SENTINEL + source
  const module = parseSync(text, { syntax: 'typescript', tsx: path.endsWith('.tsx'), target: 'es2022' })
  const bytes = Buffer.from(text)
  const lineOf = (node: Node): number => {
    const span = node['span']
    const start = isNode(span) && typeof span['start'] === 'number' ? span['start'] : module.span.start
    return (
      bytes
        .subarray(0, start - module.span.start)
        .toString()
        .split('\n').length - 1
    )
  }
  const body: unknown = module.body
  return { body: Array.isArray(body) ? body.filter(isNode) : [], lineOf }
}

/** Visits every node depth-first; `visit` returning false skips that node's children. */
export function walk(value: unknown, visit: (node: Node) => boolean | void): void {
  if (Array.isArray(value)) {
    for (const item of value) walk(item, visit)
    return
  }
  if (!isNode(value)) return
  if (visit(value) === false) return
  for (const child of Object.values(value)) walk(child, visit)
}

export const nodeType = (node: unknown): string | undefined =>
  isNode(node) && typeof node['type'] === 'string' ? node['type'] : undefined

/** Identifier name, or undefined for any other node. */
export function identifierName(node: unknown): string | undefined {
  return nodeType(node) === 'Identifier' && isNode(node) && typeof node['value'] === 'string'
    ? node['value']
    : undefined
}

/** String-literal value, or undefined for any other node. */
export function stringValue(node: unknown): string | undefined {
  return nodeType(node) === 'StringLiteral' && isNode(node) && typeof node['value'] === 'string'
    ? node['value']
    : undefined
}

/** The expressions passed to a call, unwrapping SWC's `{ spread, expression }` argument records. */
export function callArguments(call: Node): unknown[] {
  const args = call['arguments']
  return Array.isArray(args) ? args.map((arg: unknown) => (isNode(arg) ? arg['expression'] : undefined)) : []
}

export const FUNCTION_TYPES = new Set(['ArrowFunctionExpression', 'FunctionExpression', 'FunctionDeclaration'])
