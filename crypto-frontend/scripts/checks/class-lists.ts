/**
 * The complete class lists an expression can produce, for checks that must pair classes written apart
 * (semantic-marks.ts). Each alternative is one way the expression can evaluate:
 *  - `on ? 'a' : 'b'` gives `a` or `b`; `on && 'a'` gives `a` or nothing; `` `a ${x}` `` and `a + x`
 *    join their parts; arrays and the arguments of cn/clsx/cx/twMerge join every combination;
 *  - clsx objects (`{ 'bg-x': on }`) give each key or nothing;
 *  - `cva(base, { variants, compoundVariants })` gives the base with one value of each variant (or
 *    none), plus every compound variant whose conditions that choice meets — values of one variant
 *    never appear together. The configuration, the variants and their values may each be written in
 *    place or held in a constant (`variants: { tone }` with `const tone = { … }`). When a cva has more
 *    combinations than the limit, it is read value by value and pair by pair instead;
 *  - a name gives what any `const` of that name in the module was initialised with.
 * Anything else (a call to another function, a parameter) contributes nothing. When any other
 * expression has more combinations than the limit, every string written in it is read as one list.
 */
import { callArguments, identifierName, isNode, nodeType, stringValue, walk, type Node } from '../lib/ast.ts'

/** Functions that assemble class strings. */
export const CLASS_BUILDERS = new Set(['cva', 'cn', 'clsx', 'cx', 'twMerge'])

const WRAPPERS = new Set([
  'TsAsExpression',
  'TsSatisfiesExpression',
  'TsConstAssertion',
  'TsNonNullExpression',
  'ParenthesisExpression',
  'JSXExpressionContainer',
])
const LIMIT = 4096
/** How many names deep a constant may refer to another. */
const MAX_DEPTH = 8

const list = (value: unknown): unknown[] => (Array.isArray(value) ? value : [])

function unwrap(node: unknown): unknown {
  let current: unknown = node
  while (WRAPPERS.has(nodeType(current) ?? '') && isNode(current)) current = current['expression']
  return current
}

/** Every string literal and template chunk inside `value`. */
function stringsIn(value: unknown): string[] {
  if (Array.isArray(value)) return value.flatMap(stringsIn)
  if (!isNode(value)) return []
  const own = stringValue(value)
  if (own !== undefined) return [own]
  if (nodeType(value) === 'TemplateElement' && typeof value['cooked'] === 'string') return [value['cooked']]
  return Object.entries(value).flatMap(([key, child]) => (key === 'span' ? [] : stringsIn(child)))
}

const union = (...sets: string[][]): string[] => [...new Set(sets.flat())]

/** A property key as written: `tone`, `'tone'`, `1`. */
function keyText(key: unknown): string | undefined {
  const value = unwrap(key)
  return identifierName(value) ?? stringValue(value) ?? literalOf(value)
}

/** A string, number or boolean literal as text: cva matches variant values by their text. */
function literalOf(node: unknown): string | undefined {
  const value = unwrap(node)
  const type = nodeType(value)
  if (isNode(value) && (type === 'BooleanLiteral' || type === 'NumericLiteral')) return String(value['value'])
  return stringValue(value)
}

/** Initialisers of every `const` in the module, by name. */
export function constantsOf(body: readonly Node[]): ReadonlyMap<string, readonly unknown[]> {
  const constants = new Map<string, unknown[]>()
  walk(body, (node) => {
    if (nodeType(node) !== 'VariableDeclaration' || node['kind'] !== 'const') return
    for (const declarator of list(node['declarations']).filter(isNode)) {
      const name = identifierName(declarator['id'])
      if (name !== undefined) constants.set(name, [...(constants.get(name) ?? []), declarator['init']])
    }
  })
  return constants
}

interface Entry {
  key: string | undefined
  value: unknown
}

export function classLists(node: unknown, constants: ReadonlyMap<string, readonly unknown[]>): string[] {
  let overflowed = false
  /** Caps a set of lists; past the limit the result is discarded for the fallback anyway. */
  const capped = <T>(items: T[]): T[] => {
    if (items.length <= LIMIT) return items
    overflowed = true
    return items.slice(0, LIMIT)
  }
  const join = (left: readonly string[], right: readonly string[], separator: string): string[] =>
    capped([...new Set(left.flatMap((a) => right.map((b) => `${a}${separator}${b}`)))])

  const of = (value: unknown, depth: number): string[] => {
    const current = unwrap(value)
    if (!isNode(current)) return ['']
    const own = stringValue(current)
    if (own !== undefined) return [own]
    switch (nodeType(current) ?? '') {
      case 'TemplateLiteral': {
        const quasis = list(current['quasis'])
        const expressions = list(current['expressions'])
        let lists = ['']
        quasis.forEach((quasi, index) => {
          const text = isNode(quasi) && typeof quasi['cooked'] === 'string' ? quasi['cooked'] : ''
          lists = join(lists, [text], '')
          if (index < expressions.length) lists = join(lists, of(expressions[index], depth), '')
        })
        return lists
      }
      case 'BinaryExpression': {
        const operator = current['operator']
        if (operator === '+') return join(of(current['left'], depth), of(current['right'], depth), '')
        if (operator === '&&') return union(of(current['right'], depth), [''])
        if (operator === '||' || operator === '??')
          return union(of(current['left'], depth), of(current['right'], depth))
        return ['']
      }
      case 'ConditionalExpression':
        return union(of(current['consequent'], depth), of(current['alternate'], depth))
      case 'ArrayExpression':
        return list(current['elements']).reduce<string[]>(
          (lists, element) => join(lists, isNode(element) ? of(element['expression'], depth) : [''], ' '),
          [''],
        )
      case 'ObjectExpression':
        // clsx's object form: each key applies when its value is truthy.
        return list(current['properties'])
          .filter(isNode)
          .reduce<string[]>(
            (lists, property) => {
              const key = property['key']
              const options =
                nodeType(key) === 'Computed' && isNode(key) ? of(key['expression'], depth) : [keyText(key) ?? '']
              return join(lists, union(options, ['']), ' ')
            },
            [''],
          )
      case 'Identifier': {
        const initialisers = constants.get(identifierName(current) ?? '') ?? []
        if (depth >= MAX_DEPTH || initialisers.length === 0) return ['']
        return union(...initialisers.map((init) => of(init, depth + 1)))
      }
      case 'CallExpression': {
        const callee = identifierName(current['callee']) ?? ''
        if (!CLASS_BUILDERS.has(callee)) return ['']
        const args = callArguments(current)
        if (callee === 'cva') return cva(args, depth)
        return args.reduce<string[]>((lists, arg) => join(lists, of(arg, depth), ' '), [''])
      }
      default:
        return ['']
    }
  }

  /** A value written in place or held in a constant: the expression it stands for. */
  const resolved = (value: unknown, depth: number): unknown => {
    const current = unwrap(value)
    const initialisers = constants.get(identifierName(current) ?? '') ?? []
    if (initialisers.length !== 1 || depth >= MAX_DEPTH) return current
    return resolved(initialisers[0], depth + 1)
  }
  /** The entries of an object, wherever it is written: `{ a: x }`, `{ tone }`, `{ ...shared }`, a constant. */
  const entriesOf = (object: unknown, depth: number): Entry[] => {
    const value = resolved(object, depth)
    if (nodeType(value) !== 'ObjectExpression' || !isNode(value)) return []
    return list(value['properties'])
      .filter(isNode)
      .flatMap((property): Entry[] => {
        switch (nodeType(property) ?? '') {
          case 'KeyValueProperty':
            return [{ key: keyText(property['key']), value: property['value'] }]
          case 'Identifier': // shorthand `{ tone }`
            return [{ key: identifierName(property), value: property }]
          case 'SpreadElement':
            return depth < MAX_DEPTH ? entriesOf(property['arguments'], depth + 1) : []
          default:
            return []
        }
      })
  }

  const cva = (args: readonly unknown[], depth: number): string[] => {
    interface Choice {
      chosen: ReadonlyMap<string, string>
      classes: string
    }
    const bases = of(args[0], depth)
    const config = entriesOf(args[1], depth)
    const option = (name: string): unknown => config.find((entry) => entry.key === name)?.value
    const variants = entriesOf(option('variants'), depth).map((variant) => ({
      name: variant.key ?? '',
      values: entriesOf(variant.value, depth).flatMap((value) =>
        of(value.value, depth).map((classes) => ({ name: value.key ?? '', classes })),
      ),
    }))
    const combinations = variants.reduce((count, variant) => count * (variant.values.length + 1), bases.length)
    if (combinations > LIMIT) {
      // Too many to enumerate: every value alone, and every pair of values from two variants.
      const singles = variants.flatMap((variant) => variant.values.map((value) => value.classes))
      const pairs = variants.flatMap((first, index) =>
        variants
          .slice(index + 1)
          .flatMap((second) => first.values.flatMap((a) => second.values.map((b) => `${a.classes} ${b.classes}`))),
      )
      return join(bases, ['', ...singles, ...pairs], ' ')
    }
    let choices: Choice[] = bases.map((classes) => ({ chosen: new Map(), classes }))
    for (const variant of variants) {
      choices = choices.flatMap((choice) => [
        choice, // the variant left unset
        ...variant.values.map((value) => ({
          chosen: new Map([...choice.chosen, [variant.name, value.name]]),
          classes: `${choice.classes} ${value.classes}`,
        })),
      ])
    }
    const compounds = resolved(option('compoundVariants'), depth)
    const compoundList =
      nodeType(compounds) === 'ArrayExpression' && isNode(compounds) ? list(compounds['elements']) : []
    for (const compound of compoundList) {
      const entries = entriesOf(isNode(compound) ? compound['expression'] : undefined, depth)
      const classEntry = entries.find((entry) => entry.key === 'class' || entry.key === 'className')
      const conditions = entries.filter((entry) => entry !== classEntry)
      const extra = of(classEntry?.value, depth)
      // A condition whose value is not literal (`{ size: chosen }`) may or may not hold.
      const values = conditions.map((condition) => {
        const wanted = resolved(condition.value, depth)
        const elements =
          nodeType(wanted) === 'ArrayExpression' && isNode(wanted) ? list(wanted['elements']) : [{ expression: wanted }]
        const accepted = elements.map((element) => (isNode(element) ? literalOf(element['expression']) : undefined))
        const known = accepted.filter((value) => value !== undefined)
        return {
          variant: condition.key ?? '',
          accepted: known.length === accepted.length ? new Set(known) : undefined,
        }
      })
      choices = choices.flatMap((choice) => {
        const holds = new Set(
          values.map(({ variant, accepted }) => {
            if (accepted === undefined) return 'maybe'
            const chosen = choice.chosen.get(variant)
            return chosen !== undefined && accepted.has(chosen) ? 'yes' : 'no'
          }),
        )
        if (holds.has('no')) return [choice]
        const applied = extra.map((classes) => ({ chosen: choice.chosen, classes: `${choice.classes} ${classes}` }))
        return holds.has('maybe') ? [choice, ...applied] : applied
      })
      choices = capped(choices)
    }
    return [...new Set(choices.map((choice) => choice.classes))]
  }

  const lists = of(node, 0)
  return overflowed ? [stringsIn(node).join(' ')] : lists
}
