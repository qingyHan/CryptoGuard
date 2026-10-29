/**
 * Phosphor ships every icon in six weights, each a full set of SVG paths, and the icon component picks
 * one at render time, so every weight of every imported icon reaches the bundle. The application draws
 * only the weights listed here; the build drops the others from each icon's definitions.
 * `tests/scripts/perf/phosphor-weights.test.ts` fails when source code asks for a weight not kept.
 */
import { parseSync } from 'vite'

/**
 * The weights the application draws: `regular` by default, the others where a component asks. Each weight
 * kept costs every icon of every chunk its paths, so a weight is kept only while something draws it.
 */
export const KEPT_WEIGHTS: readonly string[] = ['regular', 'duotone', 'fill']

/** An icon definitions module of the Phosphor React package. */
export const PHOSPHOR_DEFS = /@phosphor-icons[\\/]react[\\/]dist[\\/]defs[\\/][^\\/]+\.js$/

interface Node {
  type: string
  start: number
  end: number
  [key: string]: unknown
}

const isNode = (value: unknown): value is Node =>
  typeof value === 'object' && value !== null && 'type' in value && typeof value.type === 'string'

/** Every node of the tree, depth first. */
function* nodes(root: unknown): Generator<Node> {
  if (Array.isArray(root)) {
    for (const item of root) yield* nodes(item)
    return
  }
  if (!isNode(root)) return
  yield root
  for (const [key, value] of Object.entries(root)) {
    if (key !== 'type' && key !== 'start' && key !== 'end') yield* nodes(value)
  }
}

/**
 * The definitions module with the weights not kept taken out of its `new Map([[weight, element], …])`.
 * Code that is not such a module comes back unchanged.
 */
export function keepWeights(code: string, kept: readonly string[] = KEPT_WEIGHTS): string {
  const replacements: { start: number; end: number; text: string }[] = []
  for (const node of nodes(parseSync('defs.js', code).program)) {
    if (node.type !== 'NewExpression' || !isNode(node['callee']) || node['callee']['name'] !== 'Map') continue
    const callArguments: unknown[] = Array.isArray(node['arguments']) ? node['arguments'] : []
    const entries = callArguments[0]
    if (!isNode(entries) || entries.type !== 'ArrayExpression' || !Array.isArray(entries['elements'])) continue
    const keptEntries = entries['elements'].filter(isNode).filter((element) => {
      const pair = Array.isArray(element['elements']) ? element['elements'] : []
      const weight = isNode(pair[0]) ? pair[0]['value'] : undefined
      return typeof weight !== 'string' || kept.includes(weight)
    })
    if (keptEntries.length === entries['elements'].length) continue
    const text = `[${keptEntries.map((element) => code.slice(element.start, element.end)).join(',')}]`
    replacements.push({ start: entries.start, end: entries.end, text })
  }
  return replacements
    .toSorted((a, b) => b.start - a.start)
    .reduce((result, { start, end, text }) => result.slice(0, start) + text + result.slice(end), code)
}
