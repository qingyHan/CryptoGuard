import { describe, expect, it } from 'vitest'

import { endOf, group } from '../../../scripts/lib/regex.ts'

function only<T>(value: T | null | undefined): T {
  if (value === null || value === undefined) throw new Error('expected a match')
  return value
}

describe('regex helpers', () => {
  it('returns an existing capture group and the end offset of a match', () => {
    const second = only([...'a=1 b=2'.matchAll(/(\w)=(\d)/g)].at(1))
    expect(group(second, 2)).toBe('2')
    expect(endOf(second)).toBe(7)
  })

  it('fails loudly when a capture group does not exist', () => {
    const match = only(/(a)(b)?/.exec('a'))
    expect(() => group(match, 2)).toThrow('no capture group 2')
  })

  it('fails loudly for a match without an index', () => {
    const match: RegExpMatchArray = Object.assign(['x'] as [string], {})
    expect(() => endOf(match)).toThrow('no index')
  })
})
