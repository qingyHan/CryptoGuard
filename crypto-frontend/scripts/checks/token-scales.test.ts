import { describe, expect, it } from 'vitest'

import { TOKEN_SCALES } from '../../src/shared/lib/cn/cn.ts'
import { readProjectFile } from '../lib/files.ts'

/** Names defined in base.css for a Tailwind theme namespace, e.g. "radius" → cell, control, … */
function definedIn(css: string, namespace: string): string[] {
  return [...css.matchAll(new RegExp(String.raw`^\s*--${namespace}-([\w-]+):`, 'gm'))]
    .map((match) => match[1] ?? '')
    .filter((name) => !name.includes('--'))
    .toSorted()
}

describe('token scales known to cn()', () => {
  const css = readProjectFile('src/shared/styles/base.css')

  it.each(['text', 'radius', 'shadow'] as const)('lists exactly the %s tokens defined in base.css', (scale) => {
    expect([...TOKEN_SCALES[scale]].toSorted()).toEqual(definedIn(css, scale))
  })

  it('lists exactly the colour tokens defined in base.css, besides the two keywords', () => {
    expect([...TOKEN_SCALES.color, 'current', 'transparent'].toSorted()).toEqual(definedIn(css, 'color'))
  })
})
