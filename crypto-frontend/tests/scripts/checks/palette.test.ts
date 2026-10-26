import { describe, expect, it } from 'vitest'

import {
  compareThemeMappings,
  comparePalette,
  expectedBlocks,
  parseDeclarations,
  type Palette,
  type ThemePalette,
} from '../../../scripts/checks/palette.ts'

let counter = 0
/** Every call returns a different colour, so a wrong mapping can never pass by coincidence. */
const next = (): string => `#${(0x100000 + (counter += 0x010203)).toString(16).slice(-6)}`

function theme(): ThemePalette {
  const semantic = (): ThemePalette['mark'] => ({
    critical: next(),
    high: next(),
    warning: next(),
    info: next(),
    consensus: next(),
    drift: next(),
    quarantine: next(),
    up: next(),
    down: next(),
    upCvd: next(),
    downCvd: next(),
  })
  return {
    surface: { ink0: next(), ink1: next(), ink2: next(), rule: next() },
    text: { text1: next(), text2: next(), text3: next(), brand: next() },
    control: { ruleStrong: next(), onBrand: next(), accent: next(), onAccent: next() },
    mark: semantic(),
    fg: semantic(),
    onMark: semantic(),
    badgeAlpha: 0.16,
  }
}

const palette: Palette = {
  description: 'fixture',
  themes: { dark: theme(), light: { ...theme(), badgeAlpha: 0.12 } },
  rules: {
    minTextContrast: 4.5,
    minControlContrast: 3,
    minGraphicContrast: 3,
    graphicContrastAccepted: [],
    separableSets: {},
    acceptedWithRedundantEncoding: [],
  },
}

function stylesheet(extra: Record<string, string[]> = {}): string {
  return [...expectedBlocks(palette)]
    .map(([selector, variables]) => {
      const lines = [...variables].map(([name, value]) => `  ${name}: ${value.toUpperCase()};`)
      return `${selector} {\n${[...lines, ...(extra[selector] ?? [])].join('\n')}\n}`
    })
    .join('\n')
}

describe('expected token blocks', () => {
  const blocks = expectedBlocks(palette)
  const dark = palette.themes.dark
  const light = palette.themes.light

  it('maps every audited role of the dark theme onto :root', () => {
    const root = blocks.get(':root')
    expect(root?.get('--cg-rule')).toBe(dark.surface.rule)
    expect(root?.get('--cg-rule-strong')).toBe(dark.control.ruleStrong)
    expect(root?.get('--cg-on-brand')).toBe(dark.control.onBrand)
    expect(root?.get('--cg-accent')).toBe(dark.control.accent)
    expect(root?.get('--cg-on-accent')).toBe(dark.control.onAccent)
    expect(root?.get('--cg-on-quarantine')).toBe(dark.onMark.quarantine)
    expect(root?.get('--cg-drift-fg')).toBe(dark.fg.drift)
    expect(root?.get('--cg-badge-alpha')).toBe('16%')
  })

  it('swaps up and down, marks and foregrounds, for the red-up convention in each theme', () => {
    expect(Object.fromEntries(blocks.get(":root[data-theme='light'][data-direction='red-up']") ?? [])).toEqual({
      '--cg-up': light.mark.down,
      '--cg-down': light.mark.up,
      '--cg-up-fg': light.fg.down,
      '--cg-down-fg': light.fg.up,
      '--cg-on-up': light.onMark.down,
      '--cg-on-down': light.onMark.up,
    })
  })

  it('uses the audited colour-vision-safe foregrounds, not the marks, for blue-orange text', () => {
    const preset = blocks.get(":root[data-direction='blue-orange']")
    expect(preset?.get('--cg-up')).toBe(dark.mark.upCvd)
    expect(preset?.get('--cg-down-fg')).toBe(dark.fg.downCvd)
    expect(preset?.get('--cg-on-down')).toBe(dark.onMark.downCvd)
  })
})

describe('palette comparison', () => {
  it('accepts a stylesheet that matches the palette, ignoring hex case', () => {
    expect(comparePalette(stylesheet(), palette)).toEqual([])
  })

  it('reports a drifted audited token', () => {
    const css = stylesheet().replace(
      `--cg-brand: ${palette.themes.dark.text.brand.toUpperCase()};`,
      '--cg-brand: #123456;',
    )
    expect(comparePalette(css, palette)).toEqual([
      {
        context: ':root',
        variable: '--cg-brand',
        value: '#123456',
        problem: `expected audited value ${palette.themes.dark.text.brand}, found #123456`,
      },
    ])
  })

  it('reports a token missing from a preset', () => {
    const css = stylesheet().replace(`--cg-down-fg: ${palette.themes.light.fg.downCvd.toUpperCase()};`, '')
    expect(comparePalette(css, palette)).toEqual([
      {
        context: ":root[data-theme='light'][data-direction='blue-orange']",
        variable: '--cg-down-fg',
        problem: 'missing',
      },
    ])
  })

  it('rejects tokens declared outside the theme selectors, including inside at-rules', () => {
    const css = `${stylesheet()}\n@media (prefers-color-scheme: light) { :root { --cg-brand: #000000; } }\n.panel { --cg-ink-1: #000000; }`
    expect(comparePalette(css, palette).map(({ context, problem }) => `${context}: ${problem}`)).toEqual([
      '@media (prefers-color-scheme: light) :root: declared outside the allowed theme selectors',
      '.panel: declared outside the allowed theme selectors',
    ])
  })

  it('allows derived tokens that only mix audited tokens', () => {
    const css = stylesheet({ ':root': ['--cg-selection: color-mix(in srgb, var(--cg-brand) 30%, transparent);'] })
    expect(comparePalette(css, palette)).toEqual([])
  })

  it('allows a soft tint at the audited badge strength, and maps it as a fill', () => {
    const css = stylesheet({
      ':root': ['--cg-tint-warning: color-mix(in srgb, var(--cg-warning) var(--cg-badge-alpha), transparent);'],
    })
    expect(comparePalette(css, palette)).toEqual([])
  })

  it('takes the badge strength from its own token only, not any other variable', () => {
    const css = stylesheet({
      ':root': ['--cg-tint-warning: color-mix(in srgb, var(--cg-warning) var(--cg-other), transparent);'],
    })
    expect(comparePalette(css, palette).map((entry) => entry.problem)).toEqual([
      'derived token must be color-mix(in srgb, var(--cg-<audited>) N% | var(--cg-badge-alpha), transparent | var(--cg-<audited>))',
    ])
  })

  const SHAPE =
    'derived token must be color-mix(in srgb, var(--cg-<audited>) N% | var(--cg-badge-alpha), transparent | var(--cg-<audited>))'
  it.each([
    ['a hex literal', 'color-mix(in srgb, var(--cg-brand) 30%, #000000)', SHAPE],
    ['an rgb() literal', 'rgb(0 0 0 / 40%)', SHAPE],
    ['a value with no token', '30%', SHAPE],
    // Colours that are not hex literals are colours all the same.
    ['a named colour', 'color-mix(in srgb, var(--cg-brand) 30%, crimson)', SHAPE],
    ['a var() fallback', 'var(--cg-nope, crimson)', SHAPE],
    [
      'a token that is not audited',
      'color-mix(in srgb, var(--cg-selection) 30%, transparent)',
      'derived token mixes a token that is not audited',
    ],
  ])('rejects a derived token built from %s', (_label, value, problem) => {
    const css = stylesheet({ ':root': [`--cg-scrim: ${value};`] })
    expect(comparePalette(css, palette).map((entry) => entry.problem)).toEqual([problem])
  })

  it('rejects anything but --cg-* tokens and color-scheme, and ignores comments', () => {
    const css = [
      stylesheet({ ':root': ['color-scheme: dark;'] }),
      '.x { --local: #ffffff; }',
      ':root { --zz-alarm: #ff0000; }',
      'body h1 { color: #777777; background: rgb(255 255 0); }',
      '.panel { color-scheme: light; }',
      '/* :root { --cg-brand: #000000; } */',
    ].join('\n')
    expect(comparePalette(css, palette).map(({ context, variable }) => `${context} ${variable}`)).toEqual([
      '.x --local',
      ':root --zz-alarm',
      'body h1 color',
      'body h1 background',
      '.panel color-scheme',
    ])
  })

  it('rejects vendor-prefixed properties, at-rule statements and unregistered derived tokens', () => {
    const css = [
      stylesheet(),
      'html { -webkit-text-fill-color: #ff0000; }',
      "@import './elsewhere.css';",
      ':root { --cg-text-4: color-mix(in srgb, var(--cg-text-3) 20%, var(--cg-ink-0)); }',
    ].join('\n')
    expect(
      comparePalette(css, palette).map(({ context, variable, problem }) => `${context} ${variable}: ${problem}`),
    ).toEqual([
      // A top-level statement has an empty context.
      " @import './elsewhere.css': not a declaration tokens.css may contain",
      'html -webkit-text-fill-color: only --cg-* tokens and color-scheme may be declared here',
      ':root --cg-text-4: neither an audited token nor a registered derived token',
    ])
  })
})

const mappingProblems = (base: string): string[] =>
  compareThemeMappings(base, palette).map(({ variable, problem }) => `${variable}: ${problem}`)

describe('theme mappings in base.css', () => {
  const problems = mappingProblems
  const COLOUR = 'a colour must map to an audited --cg-* token (or a derived token registered as a fill)'

  it('accepts colours mapped to declared tokens, the two keywords and token-based elevation', () => {
    const base = [
      '@theme inline {',
      '  --color-ink-1: var(--cg-ink-1);',
      '  --color-scrim: var(--cg-scrim);',
      '  --color-transparent: transparent;',
      '  --color-current: currentColor;',
      '  --shadow-overlay: 0 1px 0 0 var(--cg-rule), 0 12px 32px -8px var(--cg-shadow-colour);',
      '  --radius-panel: 10px;',
      '}',
    ].join('\n')
    expect(problems(base)).toEqual([])
  })

  it('rejects unknown or literal colours, literal elevation colours and tokens declared outside tokens.css', () => {
    const base = [
      '@theme inline {',
      '  --color-alarm: var(--zz-alarm);',
      '  --color-ghost: var(--cg-ghost);',
      '  --color-red: red;',
      // A derived token used for text selection is not audited as a colour, so it is no utility.
      '  --color-selection: var(--cg-selection);',
      '  --shadow-x: 0 0 4px black;',
      '}',
      "html[data-theme='light'] { --cg-text-1: var(--cg-rule); }",
    ].join('\n')
    expect(problems(base)).toEqual([
      `--color-alarm: ${COLOUR}`,
      `--color-ghost: ${COLOUR}`,
      `--color-red: ${COLOUR}`,
      `--color-selection: ${COLOUR}`,
      '--shadow-x: elevation may only combine lengths with var(--cg-*) colours',
      '--cg-text-1: tokens are declared only in tokens.css',
    ])
  })
})

describe('declaration parser', () => {
  it('records the full selector and at-rule chain of each declaration', () => {
    expect(parseDeclarations('@layer base { :root { --a: 1; --b: RED; color-scheme: dark } }')).toEqual([
      { context: '@layer base :root', variable: '--a', value: '1' },
      { context: '@layer base :root', variable: '--b', value: 'red' },
      { context: '@layer base :root', variable: 'color-scheme', value: 'dark' },
    ])
  })
})
