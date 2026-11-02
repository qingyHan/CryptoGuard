import { describe, expect, it } from 'vitest'

import { isNode, parseSource } from '../../../scripts/lib/ast.ts'
import { classLists, constantsOf } from '../../../scripts/checks/class-lists.ts'

/** The class lists of the last statement's expression, with the earlier statements as constants. */
function listsOf(source: string): string[] {
  const { body } = parseSource(source, 'a.tsx')
  const last = body.at(-1)
  const expression = isNode(last) ? last['expression'] : undefined
  return classLists(expression, constantsOf(body))
    .map((list) => list.split(/\s+/).filter(Boolean).join(' '))
    .toSorted()
}

describe('classLists: every class list an expression can produce', () => {
  it('reads literals, templates and concatenation', () => {
    expect(listsOf("'a b'")).toEqual(['a b'])
    expect(listsOf('`a ${on ? "b" : "c"} d`')).toEqual(['a b d', 'a c d'])
    expect(listsOf("'a ' + (on ? 'b' : 'c')")).toEqual(['a b', 'a c'])
  })

  it('treats && as optional, || and ?? as either side, and other operators as unknown', () => {
    expect(listsOf("on && 'a'")).toEqual(['', 'a'])
    expect(listsOf("x || 'a'")).toEqual(['', 'a'])
    expect(listsOf("'a' ?? 'b'")).toEqual(['a', 'b'])
    expect(listsOf("'a' === 'b'")).toEqual([''])
  })

  it('combines arrays and the arguments of class builders', () => {
    expect(listsOf("['a', on ? 'b' : 'c', , ...more]")).toEqual(['a b', 'a c'])
    expect(listsOf("cn('a', on && 'b', clsx(['c']))")).toEqual(['a b c', 'a c'])
    expect(listsOf("format('a', 'b')")).toEqual([''])
  })

  it('reads clsx objects, with literal, numeric and computed keys', () => {
    expect(listsOf("clsx({ a: on, 'b c': off, 1: x, [on ? 'd' : 'e']: y })")).toHaveLength(24)
    expect(listsOf("clsx({ a: on, 'b c': off })")).toEqual(['', 'a', 'a b c', 'b c'])
  })

  it('follows constants, also through each other, but not indefinitely', () => {
    expect(listsOf("const A = 'a'\nconst B = cn(A, 'b')\nB")).toEqual(['a b'])
    expect(listsOf("const X = on ? 'a' : 'b'\nX")).toEqual(['a', 'b'])
    expect(listsOf('unknown')).toEqual([''])
    expect(listsOf('const L = L\nL')).toEqual([''])
  })

  it('applies one value per cva variant, and compound variants only where their conditions hold', () => {
    const source = [
      'cva("base", {',
      '  variants: { size: { sm: "s", lg: "l" }, on: { true: "o" } },',
      '  compoundVariants: [',
      '    { size: ["sm", "lg"], on: true, class: "both" },',
      '    { size: "sm", className: "small" },',
      '    { size: "xl", class: "never" },',
      '  ],',
      '  defaultVariants: { size: "sm" },',
      '})',
    ].join('\n')
    expect(listsOf(source)).toEqual([
      'base',
      'base l',
      'base l o both',
      'base o',
      'base s o both small',
      'base s small',
    ])
  })

  it('reads a cva call without configuration as its base', () => {
    expect(listsOf('cva(["a", "b"])')).toEqual(['a b'])
  })

  it('matches cva conditions by literal text, reads a compound without classes as nothing, and one with an unknown condition as maybe', () => {
    const source = [
      'cva("base", {',
      '  variants: { level: { 1: "one", 2: "two" } },',
      '  compoundVariants: [{ level: 1, class: "first" }, { level: 2 }, { level: chosen, class: "never" }],',
      '})',
    ].join('\n')
    expect(listsOf(source)).toEqual([
      'base',
      'base never',
      'base one first',
      'base one first never',
      'base two',
      'base two never',
    ])
  })

  it('reads any other expression with too many combinations as every string in one list', () => {
    const keys = Array.from({ length: 13 }, (_, index) => `'k${String(index)}': on`).join(', ')
    expect(listsOf(`clsx({ ${keys} })`)).toEqual([
      Array.from({ length: 13 }, (_, index) => `k${String(index)}`).join(' '),
    ])
    const compounds = Array.from({ length: 13 }, () => "{ class: ['c', on ? 'd' : 'e'] }").join(', ')
    expect(listsOf(`cva('base', { compoundVariants: [${compounds}] })`)[0]?.startsWith('base c d e')).toBe(true)
  })

  it('reads a cva with too many combinations value by value and pair by pair, never merging one variant', () => {
    const variants = Array.from({ length: 13 }, (_, index) => `v${String(index)}: { a: 'p${String(index)}' }`)
    const lists = listsOf(`cva('base', { variants: { ${variants.join(', ')} } })`)
    expect(lists).toHaveLength(1 + 13 + 78)
    expect(lists).toEqual(expect.arrayContaining(['base', 'base p0', 'base p0 p12']))
    expect(lists.some((list) => list.split(' ').length > 3)).toBe(false)
    const tones = Array.from({ length: 9 }, (_, index) => `t${String(index)}: 'bg-warning'`).join(', ')
    const badge = `cva('inline-flex', { variants: { shape: { dot: 'size-2 bg-current', bar: 'h-6 bg-warning' }, tone: { ${tones} }, size: { sm: 'p-1', md: 'p-2', lg: 'p-3' }, kind: { a: 'x', b: 'y' }, emphasis: { lo: 'o1', mid: 'o2', hi: 'o3' } } })`
    const badgeLists = listsOf(badge)
    expect(badgeLists.some((list) => list.includes('size-2') && list.includes('h-6'))).toBe(false)
  })
})
