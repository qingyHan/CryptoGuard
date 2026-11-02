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

/** Nodes whose text may contain `//` or `/*` without starting a comment. */
const OPAQUE = new Set(['StringLiteral', 'TemplateElement', 'RegExpLiteral', 'JSXText'])

export interface Comment {
  /** 1-based line of each line of the comment, with that line's comment text. */
  line: number
  text: string
}

/**
 * The comments of a script, one entry per line they cover. SWC does not return comments, but every
 * `//` or `/*` outside a string, template chunk, regular expression or JSX text starts one.
 */
export function commentsOf(source: string, path = 'source.ts'): Comment[] {
  const text = SENTINEL + source
  const module = parseSync(text, { syntax: 'typescript', tsx: /\.[jt]sx$/.test(path), target: 'es2022' })
  const bytes = Buffer.from(text)
  const opaque: [number, number][] = []
  walk(module.body, (node) => {
    const span = node['span']
    if (!OPAQUE.has(nodeType(node) ?? '') || !isNode(span)) return
    const { start, end } = span
    if (typeof start === 'number' && typeof end === 'number')
      opaque.push([start - module.span.start, end - module.span.start])
  })
  opaque.sort((a, b) => a[0] - b[0])

  const comments: Comment[] = []
  const add = (from: number, to: number): void => {
    const line = bytes.subarray(0, from).toString().split('\n').length - 1
    bytes
      .subarray(from, to)
      .toString()
      .split('\n')
      .forEach((part, offset) => comments.push({ line: line + offset, text: part }))
  }
  const SLASH = 0x2f
  const STAR = 0x2a
  let next = 0
  for (let index = 0; index < bytes.length; index += 1) {
    while (next < opaque.length && (opaque[next]?.[1] ?? 0) <= index) next += 1
    const range = opaque[next]
    if (range !== undefined && range[0] <= index) {
      index = range[1] - 1
      continue
    }
    if (bytes[index] !== SLASH) continue
    if (bytes[index + 1] === SLASH) {
      const end = bytes.indexOf(0x0a, index)
      add(index, end === -1 ? bytes.length : end)
      index = end === -1 ? bytes.length : end
    } else if (bytes[index + 1] === STAR) {
      const end = bytes.indexOf('*/', index + 2)
      add(index, end === -1 ? bytes.length : end + 2)
      index = end === -1 ? bytes.length : end + 1
    }
  }
  return comments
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
