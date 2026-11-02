/**
 * The audited colour palette (design/palette.json) and its mapping onto the CSS custom
 * properties in src/shared/styles/tokens.css.
 */
import { z } from 'zod'

import { group } from '../lib/regex.ts'

const hex = z.string().regex(/^#[0-9a-fA-F]{6}$/)

const SEMANTIC_KEYS = ['critical', 'high', 'warning', 'info', 'consensus', 'drift', 'quarantine', 'up', 'down'] as const

const themePaletteSchema = z.object({
  surface: z.object({ ink0: hex, ink1: hex, ink2: hex, rule: hex }),
  text: z.object({ text1: hex, text2: hex, text3: hex, brand: hex }),
  /** Primary buttons fill with `accent`; `onAccent` is their label. `onBrand` sits on `brand` (skip link, switch thumb). */
  control: z.object({ ruleStrong: hex, onBrand: hex, accent: hex, onAccent: hex }),
  mark: z.object({
    critical: hex,
    high: hex,
    warning: hex,
    info: hex,
    consensus: hex,
    drift: hex,
    quarantine: hex,
    up: hex,
    down: hex,
    upCvd: hex,
    downCvd: hex,
  }),
  fg: z.object({
    critical: hex,
    high: hex,
    warning: hex,
    drift: hex,
    info: hex,
    consensus: hex,
    quarantine: hex,
    up: hex,
    down: hex,
    upCvd: hex,
    downCvd: hex,
  }),
  /** The label colour of a solid badge filled with the mark of the same name. */
  onMark: z.object({
    critical: hex,
    high: hex,
    warning: hex,
    info: hex,
    consensus: hex,
    drift: hex,
    quarantine: hex,
    up: hex,
    down: hex,
    upCvd: hex,
    downCvd: hex,
  }),
  badgeAlpha: z.number().gt(0).lt(1),
})

const ruleSetSchema = z.object({ keys: z.array(z.string()).min(2), minDelta: z.number().positive() })

export const paletteSchema = z.object({
  description: z.string(),
  themes: z.object({ dark: themePaletteSchema, light: themePaletteSchema }),
  rules: z.object({
    minTextContrast: z.number(),
    minControlContrast: z.number(),
    minGraphicContrast: z.number(),
    /** [theme, mark key, redundant encoding that carries the meaning] for marks below minGraphicContrast. */
    graphicContrastAccepted: z.array(z.tuple([z.enum(['dark', 'light']), z.string(), z.string()])),
    separableSets: z.record(z.string(), ruleSetSchema),
    acceptedWithRedundantEncoding: z.array(z.tuple([z.string(), z.string(), z.string()])),
  }),
})

export type Palette = z.infer<typeof paletteSchema>
export type ThemePalette = z.infer<typeof themePaletteSchema>
type Theme = keyof Palette['themes']

/** The selectors allowed to declare colour tokens, and what each must contain. */
export function expectedBlocks(palette: Palette): Map<string, Map<string, string>> {
  const blocks = new Map<string, Map<string, string>>()
  const selectors: Record<Theme, { base: string; redUp: string; blueOrange: string }> = {
    dark: {
      base: ':root',
      redUp: ":root[data-direction='red-up']",
      blueOrange: ":root[data-direction='blue-orange']",
    },
    light: {
      base: ":root[data-theme='light']",
      redUp: ":root[data-theme='light'][data-direction='red-up']",
      blueOrange: ":root[data-theme='light'][data-direction='blue-orange']",
    },
  }
  for (const theme of ['dark', 'light'] as const) {
    const t = palette.themes[theme]
    const base: [string, string][] = [
      ['ink-0', t.surface.ink0],
      ['ink-1', t.surface.ink1],
      ['ink-2', t.surface.ink2],
      ['rule', t.surface.rule],
      ['rule-strong', t.control.ruleStrong],
      ['text-1', t.text.text1],
      ['text-2', t.text.text2],
      ['text-3', t.text.text3],
      ['brand', t.text.brand],
      ['on-brand', t.control.onBrand],
      ['accent', t.control.accent],
      ['on-accent', t.control.onAccent],
      ...SEMANTIC_KEYS.map((key): [string, string] => [key, t.mark[key]]),
      ...SEMANTIC_KEYS.map((key): [string, string] => [`${key}-fg`, t.fg[key]]),
      ...SEMANTIC_KEYS.map((key): [string, string] => [`on-${key}`, t.onMark[key]]),
    ]
    blocks.set(selectors[theme].base, toVariables([...base, ['badge-alpha', `${Math.round(t.badgeAlpha * 100)}%`]]))
    blocks.set(
      selectors[theme].redUp,
      toVariables([
        ['up', t.mark.down],
        ['down', t.mark.up],
        ['up-fg', t.fg.down],
        ['down-fg', t.fg.up],
        ['on-up', t.onMark.down],
        ['on-down', t.onMark.up],
      ]),
    )
    blocks.set(
      selectors[theme].blueOrange,
      toVariables([
        ['up', t.mark.upCvd],
        ['down', t.mark.downCvd],
        ['up-fg', t.fg.upCvd],
        ['down-fg', t.fg.downCvd],
        ['on-up', t.onMark.upCvd],
        ['on-down', t.onMark.downCvd],
      ]),
    )
  }
  return blocks
}

function toVariables(entries: [string, string][]): Map<string, string> {
  return new Map(entries.map(([name, value]) => [`--cg-${name}`, value.toLowerCase()]))
}

export interface Declaration {
  /** Selector chain, with any enclosing at-rule prefixed, e.g. "@media (x) :root". */
  context: string
  variable: string
  value: string
}

/**
 * Lists every declaration (custom properties and ordinary ones) together with the selector, and any
 * enclosing at-rule, it sits in. `variable` is the property name.
 */
export function parseDeclarations(css: string): Declaration[] {
  return parseStylesheet(css).declarations
}

interface Stylesheet {
  declarations: Declaration[]
  /** Statements that are not `property: value` declarations, e.g. `@import 'x'` or stray text. */
  unrecognised: { context: string; text: string }[]
}

/**
 * Splits a stylesheet into declarations and everything else, so a strict file (tokens.css) can be
 * checked fail-closed: whatever the parser does not recognise is reported, never skipped.
 * Property names may carry a vendor prefix (`-webkit-text-fill-color`) and any letter case.
 */
function parseStylesheet(css: string): Stylesheet {
  const withoutComments = css.replace(/\/\*[\s\S]*?\*\//g, '')
  const declarations: Declaration[] = []
  const unrecognised: Stylesheet['unrecognised'] = []
  const stack: string[] = []
  let buffer = ''
  for (const character of withoutComments) {
    if (character === '{') {
      stack.push(buffer.trim())
      buffer = ''
    } else if (character === '}') {
      collect(buffer)
      stack.pop()
      buffer = ''
    } else if (character === ';') {
      collect(buffer)
      buffer = ''
    } else {
      buffer += character
    }
  }
  collect(buffer)
  function collect(text: string): void {
    if (text.trim() === '') return
    const match = /^\s*(--[\w-]+|-?[a-z][\w-]*)\s*:\s*([\s\S]+?)\s*$/i.exec(text)
    const context = stack.join(' ')
    if (match === null) {
      unrecognised.push({ context, text: text.trim() })
    } else {
      declarations.push({ context, variable: group(match, 1).toLowerCase(), value: group(match, 2).toLowerCase() })
    }
  }
  return { declarations, unrecognised }
}

/**
 * Tokens that are not audited colours but derive from them. Each is registered with its use; only
 * `fill` tokens may be mapped onto Tailwind colour utilities, so a derived value can never become a
 * text colour without its own contrast audit.
 */
const DERIVED_TOKENS: ReadonlyMap<string, 'selection' | 'fill' | 'elevation'> = new Map([
  ['--cg-selection', 'selection'],
  ['--cg-scrim', 'fill'],
  ['--cg-shadow-colour', 'elevation'],
  // Soft tints for tinted badges: the semantic colour at the audited badge strength (badgeAlpha), on
  // which only the colour's -fg tone is written — the pair check:palette audits as `badge`.
  ...(['brand', 'consensus', 'warning', 'high', 'critical', 'quarantine', 'info', 'up', 'down'] as const).map(
    (tone) => [`--cg-tint-${tone}`, 'fill'] as const,
  ),
])

export interface TokenProblem {
  context: string
  variable: string
  problem: string
}

/**
 * The only shape a derived token may take: an audited token mixed with transparency or with another
 * audited token, by a fixed share or by the audited badge strength. A whitelist rather than a blacklist, so no colour literal, named colour or var()
 * fallback (`var(--cg-x, crimson)`) can slip in.
 */
const DERIVED =
  /^color-mix\(in (?:srgb|oklab), var\((--cg-[a-z0-9-]+)\) (?:\d{1,3}%|var\(--cg-badge-alpha\)), (?:transparent|var\((--cg-[a-z0-9-]+)\))\)$/

/**
 * tokens.css may declare only --cg-* tokens (and color-scheme) inside the expected selectors.
 * Audited tokens must carry exactly the audited value; any other token is derived and must match
 * DERIVED, mixing audited tokens only.
 */
export function comparePalette(css: string, palette: Palette): TokenProblem[] {
  const expected = expectedBlocks(palette)
  const auditedTokens = new Set<string>()
  for (const block of expected.values()) for (const name of block.keys()) auditedTokens.add(name)
  const problems: TokenProblem[] = []
  const seen = new Map<string, Set<string>>()
  const { declarations, unrecognised } = parseStylesheet(css)
  for (const { context, text } of unrecognised) {
    problems.push({ context, variable: text, problem: 'not a declaration tokens.css may contain' })
  }
  for (const declaration of declarations) {
    if (!declaration.variable.startsWith('--cg-')) {
      if (declaration.variable !== 'color-scheme' || !expected.has(declaration.context)) {
        problems.push({ ...declaration, problem: 'only --cg-* tokens and color-scheme may be declared here' })
      }
      continue
    }
    const block = expected.get(declaration.context)
    if (block === undefined) {
      problems.push({ ...declaration, problem: 'declared outside the allowed theme selectors' })
      continue
    }
    const set = seen.get(declaration.context) ?? new Set<string>()
    set.add(declaration.variable)
    seen.set(declaration.context, set)
    const audited = block.get(declaration.variable)
    if (audited !== undefined) {
      if (declaration.value !== audited) {
        problems.push({ ...declaration, problem: `expected audited value ${audited}, found ${declaration.value}` })
      }
    } else if (!DERIVED_TOKENS.has(declaration.variable)) {
      problems.push({ ...declaration, problem: 'neither an audited token nor a registered derived token' })
    } else {
      const match = DERIVED.exec(declaration.value)
      const references = match === null ? [] : [match[1], match[2]].filter((name) => name !== undefined)
      if (match === null) {
        problems.push({
          ...declaration,
          problem:
            'derived token must be color-mix(in srgb, var(--cg-<audited>) N% | var(--cg-badge-alpha), transparent | var(--cg-<audited>))',
        })
      } else if (references.some((name) => !auditedTokens.has(name))) {
        problems.push({ ...declaration, problem: 'derived token mixes a token that is not audited' })
      }
    }
  }
  for (const [context, block] of expected) {
    for (const variable of block.keys()) {
      if (seen.get(context)?.has(variable) !== true) {
        problems.push({ context, variable, problem: 'missing' })
      }
    }
  }
  return problems
}

const ELEVATION = /^--(shadow|inset-shadow|drop-shadow|text-shadow)-/
const TOKEN_REFERENCE = /var\((--[\w-]+)\)/g

/**
 * base.css maps tokens onto Tailwind's theme. A colour utility may only resolve to an audited token,
 * or to a derived token registered for fills (a derived value is never audited as text). Elevation may
 * only combine lengths with audited or derived tokens. Nothing in base.css may declare a --cg-* token
 * itself, so the audited values cannot be shadowed from here.
 */
export function compareThemeMappings(baseCss: string, palette: Palette): TokenProblem[] {
  const audited = new Set<string>()
  for (const block of expectedBlocks(palette).values()) for (const name of block.keys()) audited.add(name)
  const mappable = (name: string): boolean => audited.has(name) || DERIVED_TOKENS.get(name) === 'fill'
  const known = (name: string): boolean => audited.has(name) || DERIVED_TOKENS.has(name)
  const problems: TokenProblem[] = []
  for (const declaration of parseDeclarations(baseCss)) {
    const { variable, value } = declaration
    const references = [...value.matchAll(TOKEN_REFERENCE)].map((match) => group(match, 1))
    if (variable.startsWith('--cg-')) {
      problems.push({ ...declaration, problem: 'tokens are declared only in tokens.css' })
    } else if (variable.startsWith('--color-')) {
      const isKeyword = value === 'transparent' || value === 'currentcolor'
      const isToken = /^var\(--cg-[a-z0-9-]+\)$/.test(value) && references.every(mappable)
      if (!isKeyword && !isToken) {
        problems.push({
          ...declaration,
          problem: 'a colour must map to an audited --cg-* token (or a derived token registered as a fill)',
        })
      }
    } else if (ELEVATION.test(variable)) {
      const rest = value
        .replace(TOKEN_REFERENCE, (reference, name: string) => (known(name) ? ' ' : reference))
        .replace(/-?\d*\.?\d+(px|rem|em|%)?/g, ' ')
        .replace(/\binset\b|,/g, ' ')
        .trim()
      if (rest !== '') {
        problems.push({ ...declaration, problem: 'elevation may only combine lengths with var(--cg-*) colours' })
      }
    }
  }
  return problems
}
