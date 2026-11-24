import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'

import { parseSync } from 'vite'
import { describe, expect, it } from 'vitest'

import { KEPT_WEIGHTS, keepWeights, PHOSPHOR_DEFS } from '../../../scripts/build/phosphor-weights.ts'
import { identifierName, isNode, nodeType, parseSource, stringValue, walk } from '../../../scripts/lib/ast.ts'
import { listFiles } from '../../../scripts/lib/files.ts'

const DEFS = join(process.cwd(), 'node_modules/@phosphor-icons/react/dist/defs')

/** The weights a definitions module still holds. */
const weightsIn = (code: string): string[] =>
  [...code.matchAll(/\[\s*"(thin|light|regular|bold|fill|duotone)"\s*,/g)].map((match) => match[1] ?? '')

/** The string literals an expression can come to: a literal, or a choice between such; else undefined. */
function literalsOf(expression: unknown): string[] | undefined {
  const literal = stringValue(expression)
  if (literal !== undefined) return [literal]
  if (!isNode(expression)) return undefined
  if (nodeType(expression) === 'ParenthesisExpression') return literalsOf(expression['expression'])
  if (nodeType(expression) !== 'ConditionalExpression') return undefined
  const consequent = literalsOf(expression['consequent'])
  const alternate = literalsOf(expression['alternate'])
  return consequent === undefined || alternate === undefined ? undefined : [...consequent, ...alternate]
}

/** The expression given to the first attribute in `code`. */
const weightOf = (code: string): unknown => {
  let found: unknown
  walk(parseSource(code, 'probe.tsx').body, (node) => {
    if (nodeType(node) === 'JSXAttribute' && isNode(node['value'])) found = node['value']['expression']
  })
  return found
}

describe('the Phosphor weights the build keeps', () => {
  it('drops the weights the application never draws from an icon and keeps the rest intact', () => {
    const code = readFileSync(join(DEFS, 'Gauge.es.js'), 'utf8')
    expect(weightsIn(code).toSorted()).toEqual(['bold', 'duotone', 'fill', 'light', 'regular', 'thin'])
    const kept = keepWeights(code)
    expect(weightsIn(kept).toSorted()).toEqual(['duotone', 'fill', 'regular'])
    expect(parseSync('defs.js', kept).errors).toEqual([])
    // What stays is the same source text as before.
    const regular = /\[\s*"regular"[\s\S]*?\)\)\s*\]/.exec(code)?.[0]
    expect(regular).toBeDefined()
    expect(kept).toContain(regular)
    expect(kept.length).toBeLessThan(code.length * 0.8)
  })

  // Parses and checks all of the package's 1,500 icon definitions: under two seconds alone, but 36s was
  // seen inside a full parallel run, where it shares the cores and the disk with every other project.
  it('works on every icon of the package, leaving each a valid module with all the kept weights it had', () => {
    const files = readdirSync(DEFS).filter((name) => name.endsWith('.es.js'))
    expect(files.length).toBeGreaterThan(1000)
    for (const name of files) {
      expect(PHOSPHOR_DEFS.test(join(DEFS, name))).toBe(true)
      const code = readFileSync(join(DEFS, name), 'utf8')
      const kept = keepWeights(code)
      expect({ name, weights: weightsIn(kept).toSorted() }).toEqual({
        name,
        weights: weightsIn(code)
          .filter((weight) => KEPT_WEIGHTS.includes(weight))
          .toSorted(),
      })
    }
  }, 120_000)

  it('leaves code that is not an icon definition alone', () => {
    expect(PHOSPHOR_DEFS.test('/app/node_modules/@phosphor-icons/react/dist/csr/Gauge.es.js')).toBe(false)
    const code = 'const weights = new Map([["thin", 1], ["regular", 2]]); export default weights'
    expect(keepWeights(code, ['thin', 'regular'])).toBe(code)
  })

  it('is told every weight the application asks for: an icon never draws a weight the build dropped', () => {
    // Weights are written as literals (or a choice between literals) on the element, so every one the
    // application asks for can be read here; one passed through a variable, a spread or IconContext
    // could ask for a dropped weight, which draws an empty icon without any error.
    const asked = new Set<string>()
    const unreadable: string[] = []
    for (const file of listFiles('src', ['.tsx', '.ts'])) {
      const source = readFileSync(file, 'utf8')
      const { body, lineOf } = parseSource(source, file)
      walk(body, (node) => {
        if (nodeType(node) === 'ImportSpecifier' && identifierName(node['local']) === 'IconContext') {
          unreadable.push(`${file}:${String(lineOf(node))} IconContext`)
        }
        if (nodeType(node) === 'JSXOpeningElement' && (identifierName(node['name']) ?? '').endsWith('Icon')) {
          const attributes = Array.isArray(node['attributes']) ? node['attributes'] : []
          if (attributes.some((attribute) => nodeType(attribute) === 'SpreadElement')) {
            unreadable.push(`${file}:${String(lineOf(node))} spread on an icon`)
          }
        }
        if (nodeType(node) !== 'JSXAttribute' || identifierName(node['name']) !== 'weight') return
        const value =
          nodeType(node['value']) === 'JSXExpressionContainer' && isNode(node['value'])
            ? node['value']['expression']
            : node['value']
        const literals = literalsOf(value)
        if (literals === undefined) unreadable.push(`${file}:${String(lineOf(node))} weight`)
        else for (const literal of literals) asked.add(literal)
      })
    }
    expect(unreadable).toEqual([])
    expect(asked.size).toBeGreaterThan(0)
    expect([...asked].filter((weight) => !KEPT_WEIGHTS.includes(weight))).toEqual([])
    // It parses every source file, so its time grows with the application and with the gate's parallel load;
    // the time is not what it checks.
  }, 60_000)

  it('reads a weight only as literals: a variable or a call is not a weight it can check', () => {
    expect(literalsOf(weightOf(`<A weight={on ? 'fill' : ('regular')} />`))).toEqual(['fill', 'regular'])
    expect(literalsOf(weightOf(`<A weight={chosen} />`))).toBeUndefined()
    expect(literalsOf(weightOf(`<A weight={on ? 'fill' : pick()} />`))).toBeUndefined()
  })
})
