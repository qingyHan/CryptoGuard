import { describe, expect, it } from 'vitest'

import { findAstViolations } from './ast-red-line-rules.ts'

/** The exact set of rules a snippet breaks: an extra or missing rule fails the test (B0-审查-3 建议-6). */
const rulesHit = (path: string, source: string): string[] =>
  [...new Set(findAstViolations(path, source).map((v) => v.rule))].toSorted()

const TS = 'src/pages/a/a.ts'
const UI = 'src/pages/a/A.tsx'
const QUERIES = 'src/domains/alpha/api/queries.ts'

describe('syntax-level red lines: every spelling of a forbidden use is caught', () => {
  it.each([
    // B0-审查-2 阻断-2: each of these passed the line-based rules.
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
    // B0-审查-4 应修-1: a same-named declaration elsewhere, `declare`, and aliasing used to switch rules off.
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
    // B0-审查-5 应修-2: a same-named const inside one block used to hide the global for the whole module.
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
    // B0-审查-5 建议-1: every element leads back to its document.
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
    // B0-审查-4 应修-6: SVG lines in the faint graphic tier.
    [UI, 'export const A = () => <line stroke="var(--cg-drift)" />', ['semantic-lines-use-fg']],
    // B0-审查-5 应修-5: size and colour written apart in one cva/cn call.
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
    // B0-审查-3 应修-6: tokens written from script.
    [TS, "el.style.setProperty('--cg-text-1', 'x')", ['tokens-declared-only-in-tokens-css']],
    [
      UI,
      "export const A = () => <p style={{ ['--cg-text-1' as string]: v }} />",
      ['tokens-declared-only-in-tokens-css'],
    ],
    // B0-审查-3 应修-7: design values and named colours outside the tokens.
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
  // B0-审查-3 应修-9: each of these was reported by the name-list version of the rules.
  it.each([
    [TS, '// el.innerHTML = html is forbidden; comments are not code'],
    // B0-审查-4 应修-1: specifiers and business comparisons are not uses of a global.
    [TS, "export { Image } from './image/Image'"],
    // B0-审查-5 建议-5: comparing with a global object or asking its type reads nothing off it.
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
    ['src/pages/a/a.test.ts', 'expect(el.innerHTML).toBe("")'],
    ['src/testing/render.tsx', 'export const isJsdom = true'],
    ['scripts/checks/x.ts', 'process.exit(1)'],
  ])('%s: %s', (path, source) => {
    expect(rulesHit(path, source)).toEqual([])
  })
})

describe('api/queries.ts exposes only its own factories', () => {
  // B0-审查-3 应修-4: DTOs and api internals reached pages through queries.ts.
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
    expect(findAstViolations(QUERIES, source).map((v) => [v.rule, v.line])).toEqual([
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
    expect(findAstViolations(QUERIES, source)).toEqual([])
  })

  // B0-审查-4 应修-4: the blacklist let functions, arrays and calls carry imports out; now a whitelist.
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
    expect(findAstViolations(QUERIES, source).map((v) => v.line)).toEqual([3, 4, 5, 6, 7, 8, 9, 10])
  })

  // B0-审查-5 应修-3: one local alias made an import look like data.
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
    expect(findAstViolations(QUERIES, source).map((v) => v.line)).toEqual([4, 6, 8, 9])
  })

  // B0-审查-5 建议-4: the key-factory shapes TanStack recommends.
  it('accepts self-referencing key factories, spreads, member access on parameters and negative numbers', () => {
    const source = [
      'export const alertKeys = {',
      "  all: ['alerts'] as const,",
      "  lists: () => [...alertKeys.all, 'list'] as const,",
      '  list: (filter: { level: string }) => [...alertKeys.lists(), filter.level, -1] as const,',
      '}',
    ].join('\n')
    expect(findAstViolations(QUERIES, source)).toEqual([])
  })

  it('accepts methods, template keys and functions with several returns', () => {
    const source = [
      "export const keys = { detail(id: string) { return ['alerts', id] as const }, tag: (id: string) => `alert-${id}` }",
      'export function pick(id: string) { if (id) { return [id] as const } return [] as const }',
    ].join('\n')
    expect(findAstViolations(QUERIES, source)).toEqual([])
  })

  it('rejects let, getters, template keys built from imports and functions without a return', () => {
    const source = [
      "import { send } from '@/shared/lib/http'",
      "export let mutable = ['a']",
      'export const getters = { get x() { return 1 } }',
      'export const tag = `x-${send}`',
      'export function nothing() { send() }',
    ].join('\n')
    expect(findAstViolations(QUERIES, source).map((v) => v.line)).toEqual([2, 3, 4, 5])
  })

  it('accepts query keys as data, including parameters of key functions', () => {
    const source = [
      "export const alertKeys = { all: ['alerts'] as const, list: (filter: string) => ['alerts', 'list', filter] as const }",
    ].join('\n')
    expect(findAstViolations(QUERIES, source)).toEqual([])
  })
})
