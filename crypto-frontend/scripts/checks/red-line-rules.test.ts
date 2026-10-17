import { describe, expect, it } from 'vitest'

import { findViolations, linesOfBlock, withoutComments } from './red-line-rules.ts'

/** The exact, sorted set of rules a line breaks: an extra or a missing rule fails (B0-审查-3 建议-6). */
const rulesHit = (path: string, line: string): string[] =>
  [...new Set(findViolations(path, line).map((violation) => violation.rule))].toSorted()

const UI = 'src/pages/a/A.tsx'
const TS = 'src/pages/a/a.ts'
const CSS = 'src/pages/a/a.css'
const BASE = 'src/shared/styles/base.css'
const TEST = 'src/pages/a/a.test.ts'
const STORE = 'src/shared/lib/storage/store.ts'

describe('red-line rules: violations', () => {
  it.each([
    [UI, '<div className="el-table">', ['no-element-plus-residue']],
    [UI, "ElMessage.error('x')", ['no-element-plus-residue']],
    [UI, "const c = '#ff0000'", ['no-hard-coded-colour']],
    [UI, 'style={{ color: "rgb(1, 2, 3)" }}', ['no-hard-coded-colour']],
    [UI, "const c = 'color-mix(in srgb, red, blue)'", ['no-hard-coded-colour']],
    [UI, '<path fill="crimson" />', ['no-hard-coded-colour']],
    [BASE, 'color: lab(50% 40 59);', ['no-hard-coded-colour']],
    ['index.html', '<meta name="theme-color" content="#0d1321">', ['no-hard-coded-colour']],
    // B0-审查-3 应修-7: every named and system colour, in any CSS value.
    [CSS, '.x { border: 1px solid red; }', ['no-hard-coded-colour']],
    [CSS, '  outline: 2px solid hotpink;', ['no-hard-coded-colour']],
    [CSS, '  background-color: rebeccapurple;', ['no-hard-coded-colour']],
    [CSS, '  color: Highlight;', ['no-hard-coded-colour']],
    [CSS, '  initial-value: firebrick;', ['no-hard-coded-colour']],
    [UI, '<stop stop-color="firebrick" />', ['no-hard-coded-colour']],
    [UI, '<p className="text-red-500">', ['no-default-tailwind-colour']],
    [UI, '<p className="border-t-red-500 bg-white">', ['no-default-tailwind-colour']],
    [UI, '<p className="text-[red]">', ['no-arbitrary-design-values', 'no-default-tailwind-colour']],
    [UI, '<p className="bg-[#fff]">', ['no-default-tailwind-colour', 'no-hard-coded-colour']],
    [UI, '<p className="[color:crimson]">', ['no-arbitrary-design-values', 'no-hard-coded-colour']],
    [UI, '<p className="[box-shadow:0_0_4px_black]">', ['no-arbitrary-design-values']],
    [UI, '<p className="[border-radius:7px] [font-size:15px]">', ['no-arbitrary-design-values']],
    [CSS, 'color: inherit !important;', ['no-important']],
    [UI, '<p className="bg-ink-1! px-2">', ['no-important']],
    [UI, "cn('!px-2', other)", ['no-important']],
    [UI, '<div dangerouslySetInnerHTML={x} />', ['no-raw-html']],
    [TS, 'el.innerHTML = html', ['no-raw-html']],
    [TS, 'el.innerHTML += html', ['no-raw-html']],
    [TS, 'el.setHTMLUnsafe(html)', ['no-raw-html']],
    [TS, 'range.createContextualFragment(html)', ['no-raw-html']],
    [TS, 'const v = x as unknown as T', ['no-type-escape-hatch']],
    [TS, '// @ts-expect-error: a reason long enough', ['no-type-escape-hatch']],
    [TS, 'if (window.confirm.mock) {}', ['no-test-awareness']],
    [TS, 'if (import.meta.vitest) {}', ['no-test-awareness']],
    [TS, 'const api = import.meta.env.VITE_API_BASE_URL', ['env-through-config-module']],
    [TS, "localStorage.setItem('k', v)", ['no-direct-web-storage']],
    [TS, "document.cookie = 'theme=dark'", ['no-direct-web-storage']],
    [STORE, "localStorage.setItem('accessToken', token)", ['no-credentials-in-storage']],
    [STORE, "document.cookie = 'access_token=' + t", ['no-credentials-in-storage']],
    [TS, "await fetch('/x')", ['network-through-transport']],
    [TS, "await fetch('/x') // load once", ['network-through-transport']],
    [TS, "const socket = new WebSocket('/ws')", ['network-through-transport']],
    [TS, "const path = '/api/alerts'", ['network-through-transport']],
    [
      'src/domains/alerts/api/client.ts',
      "const list = endpoint('GET', '/alerts')",
      ['endpoints-declared-in-one-place'],
    ],
    [
      'src/domains/alerts/index.ts',
      "export type { AlertDto } from './api/dto'",
      ['domain-index-exposes-public-layers', 'no-dto-re-export'],
    ],
    [
      'src/domains/alerts/api/queries.ts',
      "export * from './dto'",
      ['no-dto-re-export', 'queries-export-only-own-factories'],
    ],
    [TS, '// TODO wire later', ['no-unfinished-work']],
    ['vite.config.ts', '// FIXME later', ['no-unfinished-work']],
    [TEST, "it.skip('x', () => {})", ['no-skipped-tests']],
    [TEST, "describe.only('x', () => {})", ['no-skipped-tests']],
    [TEST, "it('c', (ctx) => { ctx.skip(); })", ['no-skipped-tests']],
    ['e2e/a.spec.ts', "test.fail('x', async () => {})", ['no-skipped-tests']],
    // FIXME is also an unfinished-work marker, so this line breaks both rules.
    ['e2e/a.spec.ts', "test.fixme('x', async () => {})", ['no-skipped-tests', 'no-unfinished-work']],
    ['e2e/a.spec.ts', "xtest('x', async () => {})", ['no-skipped-tests']],
    ['src/composables/useX.ts', 'export const x = 1', ['no-vue-era-naming']],
    ['src/pages/a/AlertsWorkspace.tsx', 'export const x = 1', ['no-vue-era-naming']],
    [UI, 'export function AlertsWorkspace() {}', ['no-vue-era-naming']],
    // B0-审查-2 阻断-A: suppression comments switched the whole Oxlint gate off.
    [TS, '/* eslint-disable */', ['no-lint-suppression']],
    [TS, '// oxlint-disable-next-line typescript/no-explicit-any', ['no-lint-suppression']],
    [TS, 'const a = 1 // eslint-disable-line', ['no-lint-suppression']],
    ['vite.config.ts', '/* eslint no-console: "off" */', ['no-lint-suppression']],
    ['e2e/a.spec.ts', '/* oxlint-enable */', ['no-lint-suppression']],
    // B0-审查-2 应修-J: coverage thresholds were bypassed with ignore comments.
    [TS, '/* v8 ignore start */', ['no-coverage-suppression']],
    [TS, '/* istanbul ignore file */', ['no-coverage-suppression']],
    ['scripts/checks/x.ts', '/* c8 ignore next */', ['no-coverage-suppression']],
    // 05 §6.1: own modules are not mocked, in any of Vitest's spellings (B0-审查-3 建议-4).
    [TEST, "vi.mock('@/domains/alerts')", ['no-mocking-own-modules']],
    [TEST, "vi.doMock('./api', () => ({}))", ['no-mocking-own-modules']],
    [TEST, "vi.mock(import('../model'))", ['no-mocking-own-modules']],
    [TEST, "vi.mock('/src/domains/alerts')", ['no-mocking-own-modules']],
    // B0-审查-2 应修-D: arbitrary values and the v4 variable shorthand bypassed the token scales.
    [UI, '<p className="rounded-[7px]">', ['no-arbitrary-design-values']],
    [UI, '<p className="rounded-tl-[3px]">', ['no-arbitrary-design-values']],
    [UI, '<p className="text-[15px]">', ['no-arbitrary-design-values']],
    [UI, '<p className="shadow-[0_0_4px_black]">', ['no-arbitrary-design-values']],
    [UI, '<p className="leading-[1.9] tracking-[0.2em]">', ['no-arbitrary-design-values']],
    [UI, '<p className="text-(--zz)">', ['no-arbitrary-design-values']],
    [UI, '<p className="bg-(--cg-critical)">', ['no-arbitrary-design-values']],
    // B0-审查-2 应修-C: audited tokens were overridden outside tokens.css.
    [BASE, "html[data-theme='light'] { --cg-text-1: var(--cg-rule); }", ['tokens-declared-only-in-tokens-css']],
    [UI, '<p className="[--cg-text-1:var(--cg-ink-0)]">', ['tokens-declared-only-in-tokens-css']],
    [UI, "<p style={{ '--cg-text-1': value }} />", ['tokens-declared-only-in-tokens-css']],
    [BASE, '.x { color: inherit !important; }', ['no-important']],
    ['src/shared/styles/tokens.css', '--cg-x: 1 !important;', ['no-important']],
    // B0-审查-2 应修-H: DTOs and the HTTP client reached pages through the domain index.
    ['src/domains/alpha/index.ts', "export * from './api/types'", ['domain-index-exposes-public-layers']],
    [
      'src/domains/alpha/index.ts',
      "export { http as alphaHttp } from './api/client'",
      ['domain-index-exposes-public-layers'],
    ],
    [
      'src/domains/alpha/index.ts',
      "export type { AlphaWire } from './api/wire'",
      ['domain-index-exposes-public-layers'],
    ],
    ['src/domains/alpha/index.ts', "export { http } from '@/shared/lib/http'", ['domain-index-exposes-public-layers']],
    [
      'src/domains/alpha/api/queries.ts',
      "export type { AlphaDto } from './types'",
      ['queries-export-only-own-factories'],
    ],
    // B0-审查-3 建议-1, 2: scripts that escape every JavaScript red line.
    ['index.html', '<script>document.body.innerHTML = location.hash</script>', ['no-inline-script']],
    ['index.html', '<body onload="start()">', ['no-inline-script']],
    ['index.html', '<script src="data:text/javascript,alert(1)"></script>', ['no-inline-script']],
    ['public/logo.svg', '<svg><script>fetch("/x")</script></svg>', ['no-inline-script']],
    ['src/pages/a/evil.js', 'export const a = 1', ['typescript-only']],
    ['public/track.js', 'fetch("/x")', ['typescript-only']],
    // B0-审查-3 应修-10: thin marks in the faint graphic tier.
    [UI, '<p className="text-warning">', ['semantic-lines-use-fg']],
    [UI, '<p className="border-l-high ring-consensus">', ['semantic-lines-use-fg']],
    [UI, '<line className="stroke-drift" />', ['semantic-lines-use-fg']],
    // B0-审查-4 应修-6: dots and hairlines drawn as small filled boxes, and CSS lines.
    [UI, '<span className="size-1.5 rounded-full bg-drift" />', ['semantic-lines-use-fg']],
    [UI, '<div className="h-px w-full bg-warning" />', ['semantic-lines-use-fg']],
    [CSS, '.tick { stroke: var(--cg-drift); stroke-width: 1px; }', ['semantic-lines-use-fg']],
    [BASE, '  -webkit-text-fill-color: var(--cg-warning);', ['semantic-lines-use-fg']],
    [UI, '<p className="[-webkit-text-fill-color:var(--cg-warning)]">', ['no-arbitrary-design-values']],
    // B0-审查-5 应修-5: opacity modifiers, arbitrary small sizes, stacked variants and shadows.
    [UI, '<div className="h-px w-full bg-warning/60" />', ['semantic-lines-use-fg']],
    [UI, '<div className="h-[1px] w-full bg-drift" />', ['semantic-lines-use-fg']],
    [UI, '<div className="h-0.25 w-full bg-drift" />', ['semantic-lines-use-fg']],
    [UI, '<span className="size-[6px] rounded-full bg-drift" />', ['semantic-lines-use-fg']],
    [UI, '<span className="size-1.5 md:hover:bg-drift" />', ['semantic-lines-use-fg']],
    [CSS, '.zz-tick { box-shadow: inset 0 0 0 1px var(--cg-drift); }', ['semantic-lines-use-fg']],
    // B0-审查-4 应修-2: expected failures declared at run time.
    ['e2e/a.spec.ts', "test('x', async ({ page }, testInfo) => { testInfo.fail() })", ['no-skipped-tests']],
    ['e2e/a.spec.ts', 'test.info().fail()', ['no-skipped-tests']],
    [TEST, 'Object.assign(task, { fails: true })', ['no-skipped-tests', 'no-test-result-tampering']],
    // B0-审查-5 应修-1, 建议-2: rewriting the recorded result, or the matcher, turns a failure into a pass.
    [TEST, "afterEach(({ task }) => { if (task.result) task.result.state = 'pass' })", ['no-test-result-tampering']],
    [TEST, 'onTestFailed(() => { ctx.task.result!.errors = [] })', ['no-test-result-tampering']],
    [TEST, "const r = task['result']", ['no-test-result-tampering']],
    [TEST, 'expect.extend({ toBe: () => ({ pass: true, message: () => "" }) })', ['no-test-result-tampering']],
    // B0-审查-5 §8 复核-应修-1: the same rewrite through aliases, and Playwright's testInfo.
    [TEST, "afterEach(({ task: t }) => { t.result!.state = 'pass' })", ['no-test-result-tampering']],
    [TEST, 'const t = ctx.task', ['no-test-result-tampering']],
    [TEST, 'const e = expect', ['no-test-result-tampering']],
    [TEST, "expect['extend']({})", ['no-test-result-tampering']],
    [
      'e2e/a.spec.ts',
      "test.afterEach(async ({}, info) => { info.status = 'passed'; info.errors = [] })",
      ['no-test-result-tampering'],
    ],
    ['e2e/a.spec.ts', "Object.assign(testInfo, { status: 'passed' })", ['no-test-result-tampering']],
    ['e2e/a.spec.ts', "Reflect.set(testInfo, 'status', 'passed')", ['no-test-result-tampering']],
  ])('%s: %s → %j', (path, line, rules) => {
    expect(rulesHit(path, line)).toEqual(rules)
  })
})

describe('red-line rules: allowed code', () => {
  it.each([
    ['src/shared/styles/tokens.css', '--cg-ink-0: #0d1321;'],
    [BASE, '--color-ink-0: var(--cg-ink-0);'],
    [BASE, "  font-family: 'Archivo Variable', 'PingFang SC', sans-serif;"],
    [CSS, '.panel:hover { color: var(--cg-text-1); transition: color 120ms ease-out; }'],
    ['src/domains/alpha/index.ts', "export { alphaQueries } from './api/queries'"],
    ['src/domains/alpha/index.ts', "export type { Alpha, AlphaStatus } from './model'"],
    ['src/domains/alpha/index.ts', "export { AlphaPanel } from './ui/AlphaPanel'"],
    ['src/domains/alpha/index.ts', "export { useAlphaUpdates } from './realtime'"],
    [UI, '<p className="w-[37px] rounded-panel text-sm leading-none">'],
    [UI, '<p className="text-warning-fg bg-warning fill-drift border-rule-strong">'],
    [UI, "const label = '红色预警（red alert）'"],
    [TEST, "vi.mock('some-library')"],
    [TS, "const note = 'v8 引擎'"],
    [STORE, "localStorage.getItem('cg.preferences')"],
    ['src/shared/lib/env/env.ts', 'export const apiBase = import.meta.env.VITE_API_BASE_URL'],
    ['src/shared/lib/http/client.ts', 'const response = await fetch(url, init)'],
    ['src/domains/alerts/api/endpoints.ts', "list: endpoint('GET', '/alerts'),"],
    [TEST, 'vi.fn().mock.calls'],
    [UI, '<p className="text-text-2 bg-ink-1 w-[37px]">已隔离</p>'],
    [UI, 'if (isReady && !isOpen) return null'],
    [UI, "const label = isOpen ? '收起' : '展开'"],
    // B0-审查-4 建议-3: names that are not colours, and areas that may use the graphic tier.
    [CSS, '.price { animation: highlight 600ms ease-out; }'],
    [CSS, '.a { grid-area: canvas; }'],
    [CSS, ".a::after { content: 'Mark'; }"],
    [CSS, '/* Note: white text on brand chip */'],
    [UI, '<Icon name="caret-down" />'],
    [TS, '// never use text-high here'],
    [UI, '<div className="h-2 w-24 rounded-panel bg-warning">'],
    [CSS, '.bar { background: var(--cg-warning); }'],
    [TEST, "expect(el).not.toHaveClass('text-warning')"],
    // Comments are prose, not code (B0-审查-3 应修-9).
    [TS, '// never call fetch() or touch localStorage here; the mock lives in tests'],
    [TS, 'const a = load() /* see document.cookie notes */'],
    ['index.html', '<script type="module" src="/src/app/main.tsx"></script>'],
  ])('%s: %s', (path, line) => {
    expect(rulesHit(path, line)).toEqual([])
  })

  it('allows !important only on motion properties inside the reduced-motion block of base.css', () => {
    const css = [
      '.a { color: inherit; }',
      '@media (prefers-reduced-motion: reduce) {',
      '  * {',
      '    animation-duration: 0.01ms !important;',
      '    color: inherit !important;',
      '  }',
      '}',
      '.b { transition: none !important; }',
    ].join('\n')
    expect(findViolations(BASE, css).map((v) => [v.rule, v.line])).toEqual([
      ['no-important', 5],
      ['no-important', 8],
    ])
    expect(findViolations(CSS, css).map((v) => v.line)).toEqual([4, 5, 8])
  })

  // B0-审查-4 建议-4: Prettier folds long values over several lines; the declaration is still one value.
  it('reads a CSS value that spans lines as one declaration', () => {
    const css = ['.a {', '  box-shadow:', '    0 0 0 1px', '    red;', '}'].join('\n')
    expect(findViolations(CSS, css).map((v) => [v.rule, v.line])).toEqual([['no-hard-coded-colour', 2]])
  })

  it('allows system colours only inside a forced-colours block', () => {
    const css = [
      '@media (forced-colors: active) {',
      '  .a { outline-color: Highlight; }',
      '}',
      '.b { color: Canvas; }',
    ].join('\n')
    expect(findViolations(CSS, css).map((v) => [v.rule, v.line])).toEqual([['no-hard-coded-colour', 4]])
  })
})

describe('linesOfBlock', () => {
  it('returns the lines of the first matching block, or nothing when there is none', () => {
    const css = 'a {}\n@media x {\n  b { c: d }\n}\ne {}'
    expect([...linesOfBlock(css, /@media x/)]).toEqual([2, 3, 4])
    expect([...linesOfBlock(css, /@supports/)]).toEqual([])
  })
})

describe('withoutComments', () => {
  it('drops block comments and trailing line comments but keeps URLs inside strings', () => {
    expect(withoutComments('a() /* x */ + b() // note')).toBe('a()   + b() ')
    expect(withoutComments("const u = 'https://example.com/api/x'")).toBe("const u = 'https://example.com/api/x'")
  })
})
