import { describe, expect, it } from 'vitest'

import { builtClasses, scriptCandidates, styleCandidates } from './class-candidates.ts'

describe('class candidates', () => {
  // B0-审查-5 应修-6: these ordinary Tailwind classes failed check:dist because the source was cut at = > ( ) ,
  it('keeps variants, arbitrary variants and arbitrary values whole, like Tailwind does', () => {
    const source = '<span className="w-[calc(100%-2rem)] data-[state=open]:bg-ink-2 [&>svg]:size-4" />'
    const candidates = scriptCandidates(source)
    for (const name of ['w-[calc(100%-2rem)]', 'data-[state=open]:bg-ink-2', '[&>svg]:size-4']) {
      expect(candidates.has(name)).toBe(true)
    }
  })

  it('finds the same names in the built stylesheet after unescaping', () => {
    const css =
      '.w-\\[calc\\(100\\%-2rem\\)\\]{width:calc(100% - 2rem)}.data-\\[state\\=open\\]\\:bg-ink-2[data-state=open]{x:y}' +
      '.\\[\\&\\>svg\\]\\:size-4>svg{x:y}/* licence: example.com */'
    expect([...builtClasses(css)].toSorted()).toEqual(
      ['[&>svg]:size-4', 'data-[state=open]:bg-ink-2', 'w-[calc(100%-2rem)]'].toSorted(),
    )
  })

  // B0-审查-5 建议-6: words in comments and at-rules excused leaked classes such as .grid and .inline.
  it('does not take words from comments or at-rules as classes', () => {
    expect(scriptCandidates('// keep the 4px grid\nconst a = "px-2"').has('grid')).toBe(false)
    expect(scriptCandidates('/* inline */ const a = "px-2"').has('inline')).toBe(false)
    const css = '/* 4px grid */\n@theme inline { --x: 1px; }\n.a { @apply px-2 text-sm; }\n@utility tabular { x: y; }'
    expect([...styleCandidates(css)].toSorted()).toEqual(['px-2', 'tabular', 'text-sm'])
  })

  it('ignores the empty pieces of an @apply list with extra spaces', () => {
    expect([...styleCandidates('.a { @apply px-2   text-sm  ; }')]).toEqual(['px-2', 'text-sm'])
  })

  it('keeps URLs in strings intact rather than reading them as comments', () => {
    expect(scriptCandidates("const u = 'https://example.com/x'").has('https://example.com/x')).toBe(true)
  })
})
