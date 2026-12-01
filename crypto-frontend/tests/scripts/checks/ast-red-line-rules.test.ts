import { describe, expect, it } from 'vitest'

import { findAstViolations } from '../../../scripts/checks/ast-red-line-rules.ts'

/** The exact set of rules a snippet breaks: an extra or missing rule fails the test. */
const rulesHit = (path: string, source: string): string[] =>
  [...new Set(findAstViolations(path, source).map((v) => v.rule))].toSorted()

const TS = 'src/pages/a/a.ts'
const UI = 'src/pages/a/A.tsx'
const QUERIES = 'src/domains/alpha/api/queries.ts'

describe('syntax-level red lines: every spelling of a forbidden use is caught', () => {
  it.each([
    // Spellings that line-based matching cannot see.
    [TS, "el['innerHTML'] = html", ['no-raw-html']],
    [TS, 'el.innerHTML\n  = html', ['no-raw-html']],
    [TS, 'Object.assign(el, { outerHTML: html })', ['no-raw-html']],
    [TS, "Reflect.set(el, 'innerHTML', html)", ['no-raw-html']],
    [TS, 'el[`innerHTML`] = html', ['no-raw-html']],
    [UI, 'export const A = () => <iframe srcDoc={html} />', ['no-raw-html']],
    [TS, "const run = new Function('return 1')", ['no-raw-html']],
    [TS, 'const doc = new DOMParser().parseFromString(html, "text/html")', ['no-raw-html']],
    [TS, 'document.write(html)', ['no-raw-html']],
    [TS, "const isBot = 'webdriver' in navigator", ['no-test-awareness']],
    [TS, "const isBot = navigator['webdriver'] === true", ['no-test-awareness']],
    [TS, 'const isBot = window.navigator.webdriver', ['no-test-awareness']],
    [TS, "const isNode = 'process' in globalThis", ['no-test-awareness']],
    [TS, 'const env = globalThis.process?.env', ['no-test-awareness']],
    [TS, 'if (process.env.NODE_ENV) {}', ['no-test-awareness']],
    [TS, "const isCy = 'Cypress' in window", ['no-test-awareness']],
    [TS, "const headless = navigator.vendor.includes('Headless')", ['no-test-awareness']],
    [TS, "const bot = navigator.vendor === 'HeadlessChrome'", ['no-test-awareness']],
    [TS, "const isTest = import.meta.env.MODE === 'test'", ['no-test-awareness']],
    [TS, "const isTest = import.meta.env['VITEST']", ['no-test-awareness']],
    [TS, 'const { MODE } = import.meta.env', ['no-test-awareness']],
    [TS, 'if (import.meta.vitest) {}', ['no-test-awareness']],
    [TS, "const ua = navigator['userAgent']", ['no-user-agent-sniffing']],
    [TS, 'const mobile = /Mobile/.test(navigator.userAgent)', ['no-user-agent-sniffing']],
    [TS, 'const f = globalThis.fetch', ['network-through-transport']],
    [TS, "window['fetch']('/x')", ['network-through-transport']],
    [TS, 'const { fetch: get } = window', ['network-through-transport', 'no-global-object-alias']],
    // A same-named declaration elsewhere, `declare`, and aliasing do not switch the rules off.
    [
      TS,
      'export function title(document: { title: string }): string { return document.title }\nexport const c = document.cookie',
      ['no-direct-web-storage'],
    ],
    [TS, 'try { run() } catch (window) { log(window) }\nexport const f = window.fetch', ['network-through-transport']],
    [
      TS,
      "declare const process: { env: Record<string, string> }\nexport const v = process.env['VITEST']",
      ['no-ambient-declarations', 'no-test-awareness'],
    ],
    [TS, 'const g = globalThis\nexport const a = g.navigator', ['no-global-object-alias']],
    // A same-named const inside one block hides the global in that block only.
    [
      TS,
      'for (const navigator of [] as { webdriver: boolean }[]) void navigator\nexport const b = navigator.webdriver',
      ['no-test-awareness'],
    ],
    [
      TS,
      "export function probe(): void {\n  if (flag) { const window = { fetch: (u: string) => u }; void window }\n  void window['fetch']('/zz')\n}",
      ['network-through-transport'],
    ],
    [TS, '{ const process = { env: {} } }\nexport const v = process.env', ['no-test-awareness']],
    [
      TS,
      "switch (k) { case 1: { const document = { cookie: '' }; break } }\nexport const c = document.cookie",
      ['no-direct-web-storage'],
    ],
    [TS, 'class A { static { const process = 1 } }\nexport const e = process.env', ['no-test-awareness']],
    // Every element leads back to its document.
    [TS, 'export const c = (el: HTMLElement): string => el.ownerDocument.cookie', ['no-direct-web-storage']],
    [TS, "export const c = (el: HTMLElement): string => el.ownerDocument['cookie']", ['no-direct-web-storage']],
    [TS, 'export const run = (): void => track(window)', ['no-global-object-alias']],
    [TS, 'export const pick = (k: string): unknown => globalThis[k]', ['no-global-object-alias']],
    [TS, 'export const bot = document.defaultView?.navigator.webdriver', ['no-test-awareness']],
    [TS, 'export const n = navigator.plugins.length === 0', ['no-test-awareness']],
    [TS, "switch (navigator.vendor) { case 'HeadlessChrome': break }", ['no-test-awareness']],
    [TS, "export const re = new RegExp('headless', 'i')", ['no-test-awareness']],
    [TS, "new Audio('/beep').play()", ['network-through-transport']],
    [TS, "document.execCommand('insertHTML', false, html)", ['no-raw-html']],
    [TS, 'history.replaceState({ token }, "")', ['no-direct-web-storage']],
    [TS, 'el.style.setProperty(`--cg-${name}`, v)', ['tokens-declared-only-in-tokens-css']],
    [TS, "el.style.setProperty('--cg-' + name, v)", ['tokens-declared-only-in-tokens-css']],
    [UI, 'export const A = () => <circle fill={"red"} />', ['no-hard-coded-colour']],
    [UI, 'export const A = () => <p style={st} />', ['no-design-values-in-inline-style']],
    [UI, 'export const A = () => <p style={{ ...st, width: 3 }} />', ['no-design-values-in-inline-style']],
    [UI, "export const A = () => <p style={{ 'font-size': 15 }} />", ['no-design-values-in-inline-style']],
    // SVG lines in the faint graphic tier.
    [UI, 'export const A = () => <line stroke="var(--cg-drift)" />', ['semantic-lines-use-fg']],
    // Size and colour written apart in one cva/cn call.
    [
      TS,
      "export const dot = cva('size-1.5 rounded-full', { variants: { tone: { drift: 'bg-drift', warning: 'bg-warning' } } })",
      ['semantic-lines-use-fg'],
    ],
    [
      TS,
      "export const c = (on: boolean): string => cn('size-1.5 rounded-full', on && 'bg-drift')",
      ['semantic-lines-use-fg'],
    ],
    // Every UI event carries its window as `view`.
    [TS, 'const bot = e.view?.navigator.webdriver', ['no-test-awareness']],
    [TS, "const bot = e.view?.['navigator'].webdriver", ['no-test-awareness']],
    [TS, "const saved = e.view?.localStorage.getItem('k')", ['no-direct-web-storage']],
    [TS, "void event.view.fetch('/x')", ['network-through-transport']],
    [TS, "const s = new window['WebSocket']('/ws')", ['network-through-transport']],
    [TS, "new Image().src = '/track'", ['network-through-transport']],
    [TS, "const w = new Worker('/w.js')", ['network-through-transport']],
    [TS, "navigator.sendBeacon('/x', body)", ['network-through-transport']],
    [TS, 'const mod = await import(url)', ['network-through-transport']],
    [TS, "const store = window['localStorage']", ['no-direct-web-storage']],
    [TS, "const jar = Reflect.get(document, 'cookie')", ['no-direct-web-storage']],
    [TS, 'document.cookie = value', ['no-direct-web-storage']],
    [TS, "await caches.open('x')", ['no-direct-web-storage']],
    [TS, 'const root = await navigator.storage.getDirectory()', ['no-direct-web-storage']],
    [TS, 'window.name = token', ['no-direct-web-storage']],
    // Tokens written from script.
    [TS, "el.style.setProperty('--cg-text-1', 'x')", ['tokens-declared-only-in-tokens-css']],
    [
      UI,
      "export const A = () => <p style={{ ['--cg-text-1' as string]: v }} />",
      ['tokens-declared-only-in-tokens-css'],
    ],
    // Design values and named colours outside the tokens.
    [
      UI,
      'export const A = () => <p style={{ borderRadius: 7, fontSize: 15 }} />',
      ['no-design-values-in-inline-style'],
    ],
    [
      UI,
      "export const A = () => <p style={{ color: 'firebrick' }} />",
      ['no-design-values-in-inline-style', 'no-hard-coded-colour'],
    ],
    [UI, 'export const A = () => <circle fill="rebeccapurple" />', ['no-hard-coded-colour']],
    [TS, "export const series = { itemStyle: { borderColor: 'Highlight' } }", ['no-hard-coded-colour']],
  ])('%s: %s → %j', (path, source, rules) => {
    expect(rulesHit(path, source)).toEqual(rules)
  })

  it('reports the line the offending syntax is on', () => {
    expect(findAstViolations(TS, "const a = 1\nel['innerHTML'] = html")).toEqual([
      { rule: 'no-raw-html', path: TS, line: 2, text: "el['innerHTML'] = html" },
    ])
  })
})

describe('syntax-level red lines: ordinary code is not a forbidden use', () => {
  // Business words that match a forbidden name but are not uses of the global.
  it.each([
    [TS, '// el.innerHTML = html is forbidden; comments are not code'],
    // Specifiers and business comparisons are not uses of a global.
    [TS, "export { Image } from './image/Image'"],
    // Comparing with a global object or asking its type reads nothing off it.
    [TS, 'export const outside = (e: Event): boolean => e.target === document'],
    [TS, "export const hasWindow = typeof window !== 'undefined'"],
    // A shadow is local inside its own block, loop or case.
    [TS, 'export function f(): void { if (flag) { const fetch = api.get; fetch() } }'],
    [TS, 'for (const navigator of navigators) use(navigator.webdriver)'],
    [TS, 'export function g(): void { var process = load(); use(process.env) }'],
    [TS, 'export function h(): void { const [fetch, ...rest] = api; fetch(rest) }'],
    [TS, 'export const o = { set window(value: string) { use(value) }, get document() { return 1 } }'],
    [TS, 'export class C { set navigator(n: string) { use(n) } }'],
    [TS, "import { Image as Picture } from '@/shared/ui'\nexport const P = Picture"],
    [TS, "export type { Worker } from './model/worker'"],
    [TS, 'export const isFn = (v: unknown): boolean => v instanceof Function'],
    [TS, "export const isHeadless = (mode: string): boolean => mode === 'headless'"],
    [TS, "export const label = (name: string): boolean => name === 'Playwright 报告'"],
    [TS, "const bot = label === 'HeadlessChrome'"],
    [UI, 'export const A = () => <line stroke="var(--cg-drift-fg)" />'],
    ['src/types/globals.d.ts', 'declare const __APP_VERSION__: string'],
    [TS, "declare module '@tanstack/react-router' { interface Register { router: unknown } }"],
    [TS, '// covered by the vitest suite; never read process.env here'],
    [TS, 'export function process(alert: { id: string }): string { return alert.id }'],
    [TS, "export const STAGES = ['collect', 'process', 'store'] as const"],
    [TS, 'export interface Session { cookie: string; eval: number; userAgent: string }'],
    [TS, "export const row = { cookie: 'abc', eval: 3, name: '告警' }"],
    [TS, "export const label = 'fetch'"],
    [TS, "export const copy = ['Headless 浏览器', 'DARK MODE']"],
    [TS, "export const status = 'processing'"],
    [TS, 'export class Client { fetch(): number { return 1 } name = "x" }'],
    [TS, 'const { fetch } = api\nexport const go = (): unknown => fetch()'],
    [TS, 'const name = form.name\nexport const n = document.forms[0]?.name ?? name'],
    [TS, 'export const env = import.meta.env.DEV'],
    [UI, 'export const A = () => <Image src="/a.png" alt="" />'],
    [UI, 'export const A = () => <p style={{ width: 37, transform: `translateX(${x}px)` }} />'],
    [UI, 'export const A = () => <circle fill="var(--cg-up)" />'],
    ['src/shared/lib/http/client.ts', 'export const send = (url: string): Promise<Response> => fetch(url)'],
    ['src/shared/lib/realtime/hub.ts', "export const open = (): WebSocket => new WebSocket('/ws/websocket')"],
    [
      'src/shared/lib/storage/store.ts',
      "export const read = (): string | null => localStorage.getItem('cg.preferences')",
    ],
    ['src/shared/lib/telemetry/report.ts', 'export const agent = (): string => navigator.userAgent'],
    [
      'src/shared/charts/theme.ts',
      "export const brand = (s: CSSStyleDeclaration): string => s.getPropertyValue('--cg-brand')",
    ],
    ['tests/app/pages/a/a.test.ts', 'expect(el.innerHTML).toBe("")'],
    ['tests/support/render.tsx', 'export const isJsdom = true'],
    // A view model's own name or storage is business data, not the window's.
    [TS, 'const label = chart.view.name + chart.view.storage + chart.view.history.length'],
    ['scripts/checks/x.ts', 'process.exit(1)'],
  ])('%s: %s', (path, source) => {
    expect(rulesHit(path, source)).toEqual([])
  })
})

const marks = (source: string): boolean =>
  findAstViolations(UI, source).some((violation) => violation.rule === 'semantic-lines-use-fg')

describe('thin marks: size and colour are paired per box and per possible class list', () => {
  it.each([
    // A dot on another box drawn in the -fg colour (`bg-current` follows text-warning-fg).
    "export const b = cva('inline-flex h-5 items-center px-1.5 before:size-1.5 before:rounded-full before:bg-current', { variants: { tone: { warning: 'bg-warning/15 text-warning-fg', critical: 'bg-critical/15 text-critical-fg' } } })",
    "export const c = cn('h-5 px-1.5 bg-warning/15 text-warning-fg', '[&>i]:size-1.5 [&>i]:bg-warning-fg')",
    // Values of one variant never apply together.
    "export const v = cva('inline-flex', { variants: { shape: { dot: 'size-2 rounded-full bg-current', pill: 'h-6 px-2 bg-warning/15' } } })",
    "export const k = cva('rounded-full', { variants: { size: { sm: 'size-1.5 bg-current', lg: 'h-6' } }, compoundVariants: [{ size: 'lg', class: 'bg-drift' }] })",
    // Bars of 6px and more are areas.
    "export const bar = cn('h-2 w-24', 'bg-warning')",
    "export const meter = cn('h-1.5 w-full rounded-full', on && 'bg-info')",
    // A condition on the element itself is still that element: `[.dark_&]`, `[&:hover]`, `data-[…]`.
    "export const d = cn('h-6 px-2 [&:hover]:bg-warning data-[state=open]:bg-drift', '[.dark_&]:bg-info')",
    'export const A = ({ on }: { on: boolean }) => <i className={`h-6 px-2 ${on ? "bg-drift" : ""}`} />',
    // A fraction is relative to the container: `w-1/4` is a share bar, not a 4px line.
    "export const share = cn('h-2 w-1/4', 'bg-critical')",
    "export const done = cn('h-1.5 w-2/3 rounded-full', 'bg-warning')",
    "export const half = cn('size-1/2', 'bg-drift')",
    // A bar just over the 4px line limit is an area.
    "export const bar = cn('h-[5px] w-full', 'bg-info')",
    // 3 × 11 × 4 × 4 × 3 = 1584 combinations are enumerated: the dot and the bar of one variant never meet.
    `export const badge = cva('inline-flex', { variants: { kind: { a: 'x', b: 'y' }, tone: { ${Array.from({ length: 10 }, (_, i) => `t${String(i)}: 'text-x${String(i)}'`).join(', ')} }, size: { sm: 'p-1', md: 'p-2', lg: 'p-3' }, emphasis: { lo: 'o1', mid: 'o2', hi: 'o3' }, shape: { dot: 'size-2 bg-current', bar: 'h-6 w-full bg-warning' } } })`,
  ])('accepts %s', (source) => {
    expect(marks(source)).toBe(false)
  })

  it.each([
    "export const b = cn('before:size-1.5 before:rounded-full', 'before:bg-warning')",
    "export const c = cn('h-5 px-1.5', '[&>i]:size-1.5 [&>i]:bg-warning/60')",
    "export const v = cva('inline-flex', { variants: { shape: { dot: 'size-2 rounded-full', pill: 'h-6' }, tone: { warning: 'bg-warning' } } })",
    // Different variants do apply together: the dot gets both bg-current and bg-warning/15.
    "export const v = cva('inline-flex', { variants: { shape: { dot: 'size-2 rounded-full bg-current', pill: 'h-6 px-2' }, tone: { warning: 'bg-warning/15 text-warning-fg' } } })",
    "export const k = cva('rounded-full', { variants: { size: { sm: 'size-1.5' } }, compoundVariants: [{ size: 'sm', class: 'bg-drift' }] })",
    'export const A = ({ on }: { on: boolean }) => <i className={`size-1.5 rounded-full ${on ? "bg-drift" : ""}`} />',
    "const BASE = 'size-1.5 rounded-full'\nexport const c = (on: boolean) => cn(BASE, on && 'bg-warning')",
    "export const c = clsx({ 'size-1.5 rounded-full': true, 'bg-warning': on })",
    "export const c = cn(['h-px w-full', on ? 'bg-drift' : 'bg-rule'])",
    // Arbitrary sizes in px or rem, and the 4px boundary: a 4px bar is a line, a 6px bar an area.
    "export const c = cn('size-[0.375rem] rounded-full', 'bg-drift')",
    "export const c = cn('h-[3px] w-full', 'bg-warning')",
    "export const c = cn('h-1 w-full rounded-full', 'bg-critical/20')",
    "export const c = cn('h-2 w-2 rounded-full', 'bg-drift')",
    // Variants, their values and the whole configuration may be held in constants.
    "const tone = { warning: 'bg-warning', drift: 'bg-drift' }\nexport const dot = cva('size-2 rounded-full', { variants: { tone } })",
    "const tones = { warning: 'bg-warning' }\nexport const dot = cva('size-2 rounded-full', { variants: { tone: tones } })",
    "const config = { variants: { tone: { warning: 'bg-warning' } } }\nexport const dot = cva('size-2 rounded-full', config)",
    "const shared = { tone: { warning: 'bg-warning' } }\nexport const dot = cva('size-2', { variants: { ...shared } })",
    // Arbitrary and variable opacity, and a condition on the element itself.
    "export const c = cn('size-2 rounded-full', 'bg-warning/[0.6]')",
    "export const c = cn('size-2 rounded-full', 'bg-warning/(--alpha)')",
    "export const c = cn('h-6 [&:has(>i)]:size-2', '[&:has(>i)]:bg-warning')",
  ])('flags %s', (source) => {
    expect(marks(source)).toBe(true)
  })

  it('reads every string as one list when the combinations are too many to enumerate', () => {
    const variants = Array.from({ length: 10 }, (_, i) => `v${i}: { a: 'p-${i}', b: 'm-${i}' }`).join(', ')
    const source = `export const x = cva('size-1.5', { variants: { ${variants}, tone: { d: 'bg-drift' } } })`
    expect(marks(source)).toBe(true)
  })
})

describe.each([QUERIES, 'src/domains/alpha/api/count-queries.ts'])('%s exposes only its own factories', (queryPath) => {
  it('rejects re-exports, type exports and values that are just an import', () => {
    const source = [
      "import { send } from './client'",
      "import type { AlphaDto } from './dto'",
      "import { endpoints } from './endpoints'",
      'export { send }',
      "export * from './dto'",
      'export type { AlphaDto }',
      'export type Wire = AlphaDto',
      'export const leaked = send',
      'export const bundle = { send, list: endpoints.list }',
      'export const spread = { ...endpoints }',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => [v.rule, v.line])).toEqual([
      ['queries-export-only-own-factories', 4],
      ['queries-export-only-own-factories', 5],
      ['queries-export-only-own-factories', 6],
      ['queries-export-only-own-factories', 7],
      ['queries-export-only-own-factories', 8],
      ['queries-export-only-own-factories', 9],
      ['queries-export-only-own-factories', 10],
    ])
  })

  it('accepts factories defined in the file', () => {
    const source = [
      "import { queryOptions } from '@tanstack/react-query'",
      "import { send } from './client'",
      'export const alphaQueries = {',
      "  all: () => queryOptions({ queryKey: ['alpha'], queryFn: ({ signal }) => send(signal) }),",
      '}',
      'export function alphaDetail(id: string) { return queryOptions({ queryKey: ["alpha", id], queryFn: () => send(id) }) }',
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  // Functions, arrays and calls can carry imports out as well as a plain re-export can.
  it('rejects every export that is not a factory, a function returning one, or data', () => {
    const source = [
      "import { send, type Endpoint } from '@/shared/lib/http'",
      "import { list } from './endpoints'",
      'export const transport = (): typeof send => send',
      'export function target(): Endpoint { return list }',
      'export const pair = [send] as const',
      'export const wrapped = id(send)',
      'export const methods = { get: () => send }',
      'export const either = flag ? send : send',
      'export class Q { static send = send }',
      'export default { send }',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([3, 4, 5, 6, 7, 8, 9, 10])
  })

  it('rejects an import passed through a local constant', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      "import { list } from './endpoints'",
      'const client = send',
      'export const transport = (): typeof send => client',
      'const target = list',
      'export function zzTarget(): unknown { return target }',
      'const api = { send }',
      'export const t = () => api',
      'export const k = [client] as const',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([4, 6, 8, 9])
  })

  it('accepts self-referencing key factories, spreads, member access on parameters and negative numbers', () => {
    const source = [
      'export const alertKeys = {',
      "  all: ['alerts'] as const,",
      "  lists: () => [...alertKeys.all, 'list'] as const,",
      '  list: (filter: { level: string }) => [...alertKeys.lists(), filter.level, -1] as const,',
      '}',
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  it('accepts methods, template keys and functions with several returns', () => {
    const source = [
      "export const keys = { detail(id: string) { return ['alerts', id] as const }, tag: (id: string) => `alert-${id}` }",
      'export function pick(id: string) { if (id) { return [id] as const } return [] as const }',
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  it('rejects let, getters, template keys built from imports and functions without a return', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      "export let mutable = ['a']",
      'export const getters = { get x() { return 1 } }',
      'export const tag = `x-${send}`',
      'export function nothing() { send() }',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([2, 3, 4, 5])
  })

  it('accepts query keys as data, including parameters of key functions', () => {
    const source = [
      "export const alertKeys = { all: ['alerts'] as const, list: (filter: string) => ['alerts', 'list', filter] as const }",
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  it('accepts the query-key factory exactly as the TanStack documentation writes it', () => {
    const source = [
      'export const todoKeys = {',
      "  all: ['todos'] as const,",
      "  lists: () => [...todoKeys.all, 'list'] as const,",
      '  list: (filters: string) => [...todoKeys.lists(), { filters }] as const,',
      "  details: () => [...todoKeys.all, 'detail'] as const,",
      '  detail: (id: number) => [...todoKeys.details(), id] as const,',
      '}',
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  it('accepts optional chaining, undefined, spreads of data, operators and defaults that are data', () => {
    const source = [
      'type F = { level?: string; page?: number; tags?: { all(): string[] } }',
      'export const keys = {',
      "  a: (f?: F) => ['a', f?.level, undefined, f?.tags?.all()] as const,",
      "  b: (f: F) => ['b', f.level ?? 'all', f.page || 1, f.page === undefined ? 0 : f.page + 1, !f.level] as const,",
      "  c: (f: F) => ['c', { ...f, page: 1 }] as const,",
      "  d: (page = 1, { level = 'all' }: F = {}) => ['d', page, level] as const,",
      "  e: (a: string, b = a) => ['e', b, typeof a] as const,",
      '}',
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  it('rejects a parameter whose default value is an import, however it is bound', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      "import { list } from './endpoints'",
      'export const transport = (client = send): typeof send => client',
      'export function target({ to = list }: { to?: typeof list } = {}) { return to }',
      'export const pair = ([first] = [send]) => [first] as const',
      'export const keys = [list] as const',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([3, 4, 5, 6])
  })

  it('rejects locals of a function body, even when they hide a module constant of the same name', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      "const base = ['a'] as const",
      'export function leak() { const base = send; return base }',
      'export function local() { const key = send; return [key] as const }',
      'export const keep = () => base',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([3, 4])
  })

  it('rejects imports reached through shorthand, spreads, computed keys and conditions', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      'export const a = () => [{ send }] as const',
      'export const b = (f: object) => [{ ...f, ...send }] as const',
      'export const c = () => [{ [send.name]: 1 }] as const',
      "export const d = (f: boolean) => [f ? 'x' : send] as const",
      'export const e = (f?: string) => [f ?? send] as const',
      "export const g = () => ['x', send?.name] as const",
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([2, 3, 4, 5, 6, 7])
  })

  it('accepts every shape of parameter as data, and calls of sibling key factories', () => {
    const source = [
      'export const keys = {',
      "  all: ['k'] as const,",
      '  rest: (...ids: string[]) => [...keys.all, ...ids] as const,',
      '  tuple: ([a, , b]: string[]) => [a, b] as const,',
      '  nested: ({ a: { b }, ...others }: { a: { b: string } }) => [b, others] as const,',
      '  maybe: () => [keys?.all, keys.rest?.()] as const,',
      '}',
    ].join('\n')
    expect(findAstViolations(queryPath, source)).toEqual([])
  })

  it('rejects destructured or declared locals, computed members, plain calls and destructured exports', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      'export function a() { const { x } = send; return [x] as const }',
      'export function b() { function inner() { return 1 } return inner }',
      "export const c = (f: Record<string, string>) => [f['key']] as const",
      'export const d = () => [send()] as const',
      'export const { e } = { e: 1 }',
      'let mutable = 1',
      'export const g = () => [mutable] as const',
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([2, 3, 4, 5, 6, 8])
  })

  it('accepts a factory configured from a variable, and a meta given in shorthand only when it is data', () => {
    const source = [
      "import { queryOptions } from '@tanstack/react-query'",
      "import { send } from '@/shared/lib/http'",
      "const config = { queryKey: ['a'], queryFn: () => send() }",
      'export const a = queryOptions(config)',
      "export const b = (meta: { id: string }) => queryOptions({ queryKey: ['b'], queryFn: () => send(), meta })",
      "export const c = queryOptions({ queryKey: ['c'], queryFn: () => send(), meta: send })",
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([6])
  })

  it('reads a factory configuration through constants, and rejects one that could hide a meta', () => {
    const source = [
      "import { queryOptions } from '@tanstack/react-query'",
      "import { send } from '@/shared/lib/http'",
      "const leaky = { queryKey: ['a'], queryFn: () => send(), meta: { client: send } }",
      'export const a = queryOptions(leaky)',
      "export const b = queryOptions({ queryKey: ['b'], queryFn: () => send(), ['meta']: { client: send } })",
      "export const c = queryOptions({ queryKey: ['c'], queryFn: () => send(), ...extra })",
      'export const d = (options: object) => queryOptions(options)',
      "const key = 'meta'",
      "export const e = queryOptions({ queryKey: ['e'], queryFn: () => send(), [key]: send })",
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([4, 5, 6, 7, 9])
  })

  it('accepts the built-in conversions of data in keys, unless the module redefines them', () => {
    const source = [
      "export const keys = { page: (n: number, f?: string) => ['p', String(n), Number(f), Boolean(f)] as const }",
      "import { send as String } from '@/shared/lib/http'",
      "export const other = (n: number) => ['p', String(n)] as const",
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([1, 3])
  })

  it('requires the meta of a factory to be data, since every consumer of the query receives it', () => {
    const source = [
      "import { queryOptions } from '@tanstack/react-query'",
      "import { send } from '@/shared/lib/http'",
      "export const leak = queryOptions({ queryKey: ['a'], queryFn: () => send(), meta: { client: send } })",
      "export const ok = (id: string) => queryOptions({ queryKey: ['a', id], queryFn: () => send(id), meta: { id } })",
    ].join('\n')
    expect(findAstViolations(queryPath, source).map((v) => v.line)).toEqual([3])
  })
})
