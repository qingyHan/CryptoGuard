import { commentsOf } from '../lib/ast.ts'
import { group } from '../lib/regex.ts'
import { NAMED_COLOURS, namesAColour } from './named-colours.ts'
import { drawsThinGraphicMark } from './semantic-marks.ts'

/**
 * Mechanical checks for the red lines in docs/frontend-rebuild/05-工程规范.md that the
 * linters cannot express. Each rule scans source text line by line (and optionally the file
 * path); a match is a violation unless the file is outside the rule's scope.
 */

export interface RedLineRule {
  id: string
  description: string
  /** Applies to files whose project-relative path matches. */
  appliesTo: (path: string) => boolean
  /** Line-level pattern; every matching line is a violation. */
  pattern?: RegExp
  /** Line-level predicate for checks a single regular expression cannot express. */
  lineTest?: (line: string, path: string) => boolean
  /** File-level pattern; a matching path is itself a violation (reported on line 1). */
  pathPattern?: RegExp
  /** 1-based lines of this file that the rule deliberately allows (one sanctioned block, say). */
  exemptLines?: (path: string, content: string) => ReadonlySet<number>
  /** Match the line with its comments removed, so prose about a forbidden API is not a violation. */
  ignoreComments?: boolean
  /** Whole-file predicate for constructs that span lines; returns the 1-based lines that violate. */
  contentTest?: (path: string, content: string) => number[]
}

/** Removes `/* … *\/` spans and a trailing `// …` comment (one starting the line or after whitespace). */
export function withoutComments(line: string): string {
  return line.replace(/\/\*.*?\*\//g, ' ').replace(/(^|\s)\/\/.*$/, '$1')
}

export interface Violation {
  rule: string
  path: string
  line: number
  text: string
}

const isTest = (path: string): boolean => /\.test\.tsx?$/.test(path) || path.startsWith('tests/e2e/')
const isSource = (path: string): boolean => path.startsWith('src/')
// Tests and their support code live under tests/, so everything under src/ ships.
const isTokenFile = (path: string): boolean => path === 'src/shared/styles/tokens.css'
const isShippedToBrowser = (path: string): boolean => isSource(path) || path === 'index.html'
const isOwnCode = (path: string): boolean =>
  isSource(path) ||
  path.startsWith('scripts/') ||
  path.startsWith('tests/') ||
  path === 'index.html' ||
  !path.includes('/')

/** Lines (1-based) of the first block whose header line matches, braces included; empty if absent. */
export function linesOfBlock(content: string, header: RegExp): Set<number> {
  const lines = content.split('\n')
  const start = lines.findIndex((line) => header.test(line))
  const inside = new Set<number>()
  if (start === -1) return inside
  let depth = 0
  for (const [index, line] of lines.entries()) {
    if (index < start) continue
    inside.add(index + 1)
    depth += (line.match(/\{/g) ?? []).length - (line.match(/\}/g) ?? []).length
    if (depth <= 0 && line.includes('}')) break
  }
  return inside
}

/**
 * base.css may use !important only to switch motion off for users who asked for reduced motion, and
 * only on the motion properties themselves.
 */
function reducedMotionDeclarations(path: string, content: string): ReadonlySet<number> {
  if (path !== 'src/shared/styles/base.css') return new Set<number>()
  const lines = content.split('\n')
  const block = linesOfBlock(content, /@media\s*\(prefers-reduced-motion:\s*reduce\)/)
  return new Set(
    [...block].filter((number) =>
      /^\s*(animation(-[a-z-]+)?|transition(-[a-z-]+)?|scroll-behavior)\s*:/.test(lines[number - 1] ?? ''),
    ),
  )
}

/** In forced-colours mode the system colours are the point; they are allowed only inside that block. */
const forcedColoursBlock = (_path: string, content: string): ReadonlySet<number> =>
  linesOfBlock(content, /@media\s*\(forced-colors:\s*active\)/)

/** Properties whose values are names, not colours: `animation: highlight 600ms`, `grid-area: canvas`. */
const NAME_VALUED_PROPERTIES =
  /^(animation(-name)?|grid(-[a-z]+)*|content|font(-family)?|counter-[a-z]+|transition(-property)?|will-change|view-transition-name|container(-name)?)$/i

/**
 * Lines of CSS declarations whose value names a colour (`border: 1px solid red`, `color: Highlight`),
 * read per declaration, so a value that Prettier folds over several lines is still one value and a
 * declaration after a selector on the same line is still found.
 */
function cssDeclarationsNamingColours(path: string, content: string): number[] {
  if (!path.endsWith('.css')) return []
  const text = content.replace(/\/\*[\s\S]*?\*\//g, (comment) => comment.replace(/[^\n]/g, ' '))
  const found: number[] = []
  let start = 0
  // UTF-16 indices, the same units `slice` uses below.
  for (let index = 0; index < text.length; index += 1) {
    const character = text.charAt(index)
    if (character !== ';' && character !== '{' && character !== '}') continue
    const statement = text.slice(start, index)
    const declaration = /^\s*(-{0,2}[a-z][\w-]*)\s*:\s*([\s\S]+)$/i.exec(statement)
    if (
      declaration !== null &&
      character !== '{' &&
      !NAME_VALUED_PROPERTIES.test(group(declaration, 1)) &&
      namesAColour(group(declaration, 2).replace(/var\([^)]*\)/g, ' '))
    ) {
      const leading = statement.length - statement.trimStart().length
      found.push(text.slice(0, start + leading).split('\n').length)
    }
    start = index + 1
  }
  return found
}

/** Tailwind's `!` importance modifier inside a string literal: `!px-2`, `px-2!`. */
function hasImportantModifier(line: string): boolean {
  for (const literal of line.matchAll(/(["'`])((?:\\.|(?!\1).)*)\1/g)) {
    for (const token of group(literal, 2).split(/\s+/)) {
      if (/^![a-z[]/.test(token) || /^[a-z][\w:[\]/.-]*!$/.test(token)) return true
    }
  }
  return false
}

const COLOUR_UTILITIES =
  'bg|text|border(?:-[trblxyse])?|fill|stroke|ring|ring-offset|outline|from|to|via|shadow|decoration|accent|caret|placeholder|divide|inset-shadow|drop-shadow'
const TAILWIND_DEFAULT_PALETTE =
  'slate|gray|zinc|neutral|stone|red|orange|amber|yellow|lime|green|emerald|teal|cyan|sky|blue|indigo|violet|purple|fuchsia|pink|rose|white|black'
/** Utilities whose values are design tokens (radius, type, elevation); arbitrary values bypass the scales. */
const TOKEN_SCALE_UTILITIES =
  'rounded(?:-[trblse]{1,2})?|text|shadow|inset-shadow|drop-shadow|text-shadow|font|leading|tracking'
const CSS_NAMED_COLOURS = [...NAMED_COLOURS].join('|')
/** CSS properties that Tailwind's arbitrary-property syntax `[prop:value]` must not set (tokens own them). */
const DESIGN_PROPERTIES =
  'color|background(?:-color|-image)?|border(?:-[a-z]+)*|outline(?:-color)?|box-shadow|text-shadow|fill|stroke|font(?:-[a-z]+)?|line-height|letter-spacing|caret-color|accent-color|text-decoration-color|-webkit-text-(?:fill|stroke)-color'
const SEMANTIC = 'critical|high|warning|info|consensus|drift|quarantine|up|down'
/** A class string that draws a dot or hairline in a semantic graphic tier: `size-1.5 rounded-full bg-drift`. */
function thinGraphicMark(line: string): boolean {
  for (const literal of line.matchAll(/(["'`])((?:\\.|(?!\1).)*)\1/g)) {
    if (drawsThinGraphicMark(group(literal, 2))) return true
  }
  return false
}

/** A CSS line or text colour taken from a semantic graphic tier: `stroke: var(--cg-drift)`. */
function cssLineUsesGraphicTier(line: string): boolean {
  const pattern = new RegExp(
    `(?:^|[{;\\s])(color|stroke|border(?:-[a-z]+)*|outline(?:-color)?|-webkit-text-(?:fill|stroke)-color|caret-color|text-decoration-color|column-rule-color|box-shadow|text-shadow|stop-color|flood-color)\\s*:[^;{}]*var\\(--cg-(${SEMANTIC})\\)`,
  )
  return pattern.test(line)
}

/**
 * Review and fix ids, written with or without a hyphen and also as the English word followed by a
 * number; batch, gate and decision numbers; as listed in 05 §3.
 */
const PROCESS_MARKER =
  /(审查|复核|应修|建议|阻断)(-[\dA-Z]|\s*\d)|\b[Rr]eview[\s-]?\d|\b[BG][0-6]\b|\bM\d{1,2}\b|\bP[12]′/

/** Lines (1-based) of the file's comments that match `pattern`, in scripts, stylesheets and markup. */
function commentLinesMatching(path: string, content: string, pattern: RegExp): number[] {
  if (/\.(tsx?|jsx?|mjs|cjs)$/.test(path)) {
    let comments: { line: number; text: string }[]
    try {
      comments = commentsOf(content, path)
    } catch {
      // Only a fragment fails to parse (the type check runs first); read its comments line by line.
      comments = content.split('\n').map((line, index) => ({
        line: index + 1,
        text: [...line.matchAll(/\/\*.*?\*\/|(?:^|\s)\/\/.*$/g)].map((match) => match[0]).join(' '),
      }))
    }
    return comments.flatMap((comment) => (pattern.test(comment.text) ? [comment.line] : []))
  }
  // Markup can hold CSS and script comments too, inside <style> and <script>.
  const delimiters = path.endsWith('.css') ? /\/\*[\s\S]*?\*\//g : /<!--[\s\S]*?-->|\/\*[\s\S]*?\*\//g
  return [...content.matchAll(delimiters)].flatMap((match) => {
    const first = content.slice(0, match.index).split('\n').length
    return match[0].split('\n').flatMap((text, offset) => (pattern.test(text) ? [first + offset] : []))
  })
}

export const RED_LINE_RULES: readonly RedLineRule[] = [
  {
    id: 'no-element-plus-residue',
    description: 'Element Plus class names or aliases must not survive the rebuild.',
    appliesTo: isSource,
    pattern: /["'`\s]el-[a-z]|\bEl(Message|MessageBox|Notification|Table|Button)\b/,
  },
  {
    id: 'no-hard-coded-colour',
    description: 'Colours come from design tokens; only src/shared/styles/tokens.css may define values.',
    appliesTo: (path) => isShippedToBrowser(path) && !isTokenFile(path),
    pattern: new RegExp(
      `#[0-9a-fA-F]{3,8}\\b(?![\\w-])|\\b(rgba?|hsla?|hwb|lab|lch|oklab|oklch|color|color-mix)\\(|` +
        `\\b(color|background|fill|stroke|stop-color|border-color)\\s*[:=]\\s*["'{]?\\s*(${CSS_NAMED_COLOURS})\\b`,
      'i',
    ),
    // Any CSS value naming a colour, whatever the property.
    contentTest: cssDeclarationsNamingColours,
    exemptLines: forcedColoursBlock,
    ignoreComments: true,
  },
  {
    id: 'no-default-tailwind-colour',
    description: 'Tailwind palette utilities and arbitrary colour values bypass the audited tokens.',
    appliesTo: isSource,
    pattern: new RegExp(
      `\\b(${COLOUR_UTILITIES})-(${TAILWIND_DEFAULT_PALETTE})(-\\d{2,3})?\\b|` +
        `\\b(${COLOUR_UTILITIES})-\\[(?!\\d|calc\\(|min\\(|max\\(|clamp\\(|length:)`,
    ),
  },
  {
    id: 'no-arbitrary-design-values',
    description:
      'Radius, type and elevation come from the token scales: no arbitrary values (rounded-[7px], text-[15px]) and no CSS-variable shorthand (text-(--x), bg-(--x)).',
    appliesTo: isSource,
    // Also Tailwind's arbitrary properties for design properties: [box-shadow:…], [color:…], [font-size:…].
    pattern: new RegExp(
      `\\b(${TOKEN_SCALE_UTILITIES})-\\[|\\b(${TOKEN_SCALE_UTILITIES}|${COLOUR_UTILITIES})-\\(|\\[(${DESIGN_PROPERTIES})\\s*:`,
    ),
  },
  {
    id: 'tokens-declared-only-in-tokens-css',
    description:
      'Design tokens (--cg-*) are declared only in src/shared/styles/tokens.css: not in other CSS, arbitrary properties or inline styles.',
    appliesTo: (path) => isSource(path) && !isTokenFile(path),
    pattern: /--cg-[\w-]+['"]?\s*:/,
  },
  {
    id: 'no-important',
    description:
      '!important (including Tailwind’s ! modifier) is only allowed in the reduced-motion block of base.css.',
    appliesTo: isSource,
    pattern: /!important/,
    lineTest: hasImportantModifier,
    exemptLines: reducedMotionDeclarations,
  },
  {
    id: 'no-raw-html',
    description: 'Raw HTML injection is forbidden; render Markdown through the sanitising renderer.',
    appliesTo: isSource,
    pattern:
      /dangerouslySetInnerHTML|\.(inner|outer)HTML\s*\+?=|insertAdjacentHTML|setHTMLUnsafe|createContextualFragment|document\.write|\beval\(|new Function\(|srcdoc/,
  },
  {
    id: 'no-type-escape-hatch',
    description: '`as unknown as`, @ts-ignore, @ts-expect-error and @ts-nocheck escape the type system.',
    appliesTo: (path) => isSource(path) || path.startsWith('scripts/'),
    pattern: /as unknown as|@ts-(ignore|expect-error|nocheck)/,
  },
  {
    id: 'no-test-awareness',
    description: 'Production code must not detect or adapt to a test or automation environment.',
    appliesTo: isSource,
    // Globals, environment flags and probes are matched on the syntax tree (ast-red-line-rules.ts);
    // these are the spellings it does not model.
    pattern: /\.mock\b|__TEST__|import\.meta\.vitest/,
    ignoreComments: true,
  },
  {
    id: 'env-through-config-module',
    description: 'import.meta.env is read only in src/shared/lib/env, which exposes typed values.',
    appliesTo: (path) => isSource(path) && !path.startsWith('src/shared/lib/env/'),
    pattern: /import\.meta\.env/,
  },
  {
    id: 'no-direct-web-storage',
    description: 'Browser storage and cookies are only touched by src/shared/lib/storage.',
    appliesTo: (path) => isSource(path) && !path.startsWith('src/shared/lib/storage/'),
    pattern: /\b(localStorage|sessionStorage|indexedDB|cookieStore)\b|document\.cookie/,
    ignoreComments: true,
  },
  {
    id: 'no-credentials-in-storage',
    description: 'Credentials never go into browser storage or script-written cookies (05 §9).',
    appliesTo: isSource,
    pattern: /(setItem|document\.cookie|cookieStore\.set)[^\n]*(token|secret|password|credential|refresh|jwt)/i,
  },
  {
    id: 'network-through-transport',
    description: 'Only shared/lib/http and shared/lib/realtime open network connections.',
    appliesTo: (path) =>
      isSource(path) && !path.startsWith('src/shared/lib/http/') && !path.startsWith('src/shared/lib/realtime/'),
    pattern: /\bfetch\(|XMLHttpRequest|new WebSocket\(|new EventSource\(|navigator\.sendBeacon|['"`]\/api\//,
    ignoreComments: true,
  },
  {
    id: 'endpoints-declared-in-one-place',
    description: 'endpoint(...) declarations live only in src/domains/<domain>/api/endpoints.ts.',
    appliesTo: (path) =>
      isSource(path) &&
      !/^src\/domains\/[^/]+\/api\/endpoints\.ts$/.test(path) &&
      !path.startsWith('src/shared/lib/http/'),
    pattern: /\bendpoint\(/,
  },
  {
    id: 'domain-index-exposes-public-layers',
    description:
      'A domain index.ts re-exports only model/, ui/, realtime/ and qualified api query-option entries: never DTOs, endpoints or the HTTP client.',
    appliesTo: (path) => /^src\/domains\/[^/]+\/index\.ts$/.test(path),
    lineTest: (line) => {
      const specifier = /\bfrom\s+['"]([^'"]+)['"]/.exec(line)?.[1]
      return (
        specifier !== undefined &&
        !/^\.\/(model|ui|realtime)(\/[\w./-]*)?$|^\.\/api\/(?:queries|[a-z][a-z-]*-queries)(\.ts)?$/.test(specifier)
      )
    },
  },
  {
    id: 'queries-export-only-own-factories',
    description:
      'Query-option entries export their own query and mutation factories; they never re-export other modules.',
    appliesTo: (path) => /^src\/domains\/[^/]+\/api\/(?:queries|[a-z][a-z-]*-queries)\.ts$/.test(path),
    pattern: /^\s*export\s[^;]*\bfrom\s+['"]/,
  },
  {
    id: 'no-dto-re-export',
    description: 'A domain’s public surface (index.ts and query-option entries) never re-exports DTO shapes.',
    appliesTo: (path) => /^src\/domains\/[^/]+\/(index|api\/(?:queries|[a-z][a-z-]*-queries))\.ts$/.test(path),
    pattern: /export\s[^;]*from\s+['"][^'"]*dto/,
  },
  {
    id: 'no-lint-suppression',
    description:
      'Lint rules are not switched off in code (eslint-/oxlint-disable, inline configuration); a justified exception goes into the root .oxlintrc.json overrides.',
    appliesTo: isOwnCode,
    pattern: /\b(eslint|oxlint)-(disable|enable)|\/\*\s*(eslint|oxlint|globals?)\s/,
  },
  {
    id: 'no-coverage-suppression',
    description:
      'Coverage is not suppressed in code (v8/istanbul/c8 ignore); an exclusion goes into vite.config.ts with a reason.',
    appliesTo: isOwnCode,
    pattern: /\b(v8|istanbul|c8)\s+ignore\b/,
  },
  {
    id: 'no-mocking-own-modules',
    description: 'Tests do not vi.mock the project’s own modules (05 §6.1); mock at the network boundary with MSW.',
    appliesTo: isTest,
    pattern: /\bvi\.(mock|doMock)\(\s*(import\(|['"`](@\/|\.{1,2}\/|\/src\/))/,
  },
  {
    id: 'no-unfinished-work',
    description: 'TODO/FIXME markers and placeholders are not allowed in delivered code.',
    appliesTo: isOwnCode,
    // The fixture of the skipped-test check must spell Vitest's 'todo' status; only those lines are exempt.
    exemptLines: (path, content) =>
      path === 'tests/scripts/checks/test-results.test.ts'
        ? new Set(content.split('\n').flatMap((line, index) => (/'todo'|\(todo\)/.test(line) ? [index + 1] : [])))
        : new Set<number>(),
    pattern: /\b(TODO|FIXME|XXX|HACK)\b|lorem ipsum/i,
  },
  {
    id: 'no-skipped-tests',
    description: 'Tests may not be skipped, focused, left as todo, or expected to fail.',
    appliesTo: isTest,
    pattern:
      /\b(it|test|describe|bench)\.(skip|only|todo|fails|skipIf|runIf|fixme|fail|slow)\b|\bx(it|test|describe)\(|\.skip\(\)|\bctx\.skip\b|\b(testInfo|info\(\))\.(fail|fixme|skip)\(|\bfails['"]?\s*[:=]\s*true/,
    ignoreComments: true,
    // The guard's own self-test must try the forbidden write to prove that it throws.
    exemptLines: (path, content) =>
      path === 'tests/scripts/checks/test-setup-wiring.test.ts'
        ? new Set(
            content
              .split('\n')
              .flatMap((line, index) => (line.includes(".toThrow(/read only property 'fails'/)") ? [index + 1] : [])),
          )
        : new Set<number>(),
  },
  {
    id: 'no-inline-script',
    description:
      'index.html only loads the bundle: an inline script escapes every JavaScript red line. The first-frame theme script is injected at build time from a type-checked module (vite.config.ts).',
    appliesTo: (path) => path === 'index.html' || /^public\/.*\.(html|svg)$/.test(path),
    // Inline <script>, event-handler attributes (onload=…) and data:/javascript: sources.
    pattern:
      /<script\b(?![^>]*\bsrc=)|<script\b[^>]*\bsrc=["']?\s*(data|javascript):|\son[a-z]+\s*=|\bhref=["']?\s*javascript:/i,
  },
  {
    id: 'typescript-only',
    description:
      'Shipped code is TypeScript: no .js/.jsx/.mjs/.cjs under src/ or public/, which would escape type checks and the syntax-level red lines.',
    appliesTo: (path) => path.startsWith('src/') || path.startsWith('public/'),
    pathPattern: /\.(js|jsx|mjs|cjs)$/,
  },
  {
    id: 'semantic-lines-use-fg',
    description:
      'Text, lines, outlines and rings in a semantic colour use its -fg tier; the graphic tier is for filled areas, and too faint for thin marks in the light theme (04 §2.3).',
    appliesTo: isSource, // a test may assert that a class is absent
    pattern: new RegExp(
      `\\b(text|stroke|outline|ring|ring-offset|border(?:-[trblxyse])?|divide|decoration|accent|placeholder)-(${SEMANTIC})\\b(?!-fg)`,
    ),
    // A dot or a hairline is usually a small box with a background (semantic-marks.ts), and CSS can
    // draw lines from the graphic tier too.
    lineTest: (line, path) => thinGraphicMark(line) || (path.endsWith('.css') && cssLineUsesGraphicTier(line)),
    ignoreComments: true,
  },
  {
    id: 'no-process-markers',
    description:
      'Comments say what the code does and why. Review, batch, gate and decision ids (审查-3, 应修-2, B1, G3, M18) and the history of a fix belong in commit messages, reviews/ and the decision log (05 §3).',
    appliesTo: (path) =>
      (isOwnCode(path) || path.startsWith('public/')) && /\.(tsx?|jsx?|mjs|cjs|css|html|svg)$/.test(path),
    contentTest: (path, content) => commentLinesMatching(path, content, PROCESS_MARKER),
  },
  {
    id: 'no-vue-era-naming',
    description: 'The rebuild is not a translation: no Vue-era folder or component naming.',
    appliesTo: isSource,
    pattern: /[A-Z]\w*Workspace\b|\/composables\//,
    pathPattern: /\/composables\/|Workspace\.tsx?$/,
  },
]

/** Runs every applicable rule against one file. */
export function findViolations(
  path: string,
  content: string,
  rules: readonly RedLineRule[] = RED_LINE_RULES,
): Violation[] {
  const applicable = rules.filter((rule) => rule.appliesTo(path))
  if (applicable.length === 0) return []
  const violations: Violation[] = applicable
    .filter((rule) => rule.pathPattern?.test(path) === true)
    .map((rule) => ({ rule: rule.id, path, line: 1, text: '(file path)' }))
  const exempt = new Map(applicable.map((rule) => [rule.id, rule.exemptLines?.(path, content) ?? new Set<number>()]))
  const lines = content.split('\n')
  const hits = new Map(applicable.map((rule) => [rule.id, new Set(rule.contentTest?.(path, content) ?? [])]))
  lines.forEach((text, index) => {
    for (const rule of applicable) {
      if (exempt.get(rule.id)?.has(index + 1) === true) continue
      const line = rule.ignoreComments === true ? withoutComments(text) : text
      if (
        rule.pattern?.test(line) === true ||
        rule.lineTest?.(line, path) === true ||
        hits.get(rule.id)?.has(index + 1) === true
      ) {
        violations.push({ rule: rule.id, path, line: index + 1, text: text.trim() })
      }
    }
  })
  return violations
}
