import { describe, expect, it } from 'vitest'

import { computeCoverage } from './endpoint-coverage.ts'
import { isHttpModule, normalisePath, scanBaselineSource, scanDeclaredEndpoints } from './endpoint-scan.ts'

describe('normalisePath', () => {
  it.each([
    ['/alerts/${alertId}/read', '/alerts/{}/read'],
    ['/alerts/{alertId}/read', '/alerts/{}/read'],
    ['/market/kline?interval=1m', '/market/kline'],
    ['${streamBaseUrl()}/cognition/chat/stream', '/cognition/chat/stream'],
    ['/symbols/', '/symbols'],
  ])('%s → %s', (raw, expected) => {
    expect(normalisePath(raw)).toBe(expected)
  })
})

describe('scanBaselineSource', () => {
  it('ignores URLs without a nearby method, non-HTTP methods and absolute URLs; fetch defaults to GET', () => {
    const content = [
      "const docs = { url: '/not-a-request' }",
      "request({ url: '/alerts', method: 'options' })",
      "request({ url: 'https://example.com/x', method: 'get' })",
      'fetch(`/api/export`)',
    ].join('\n')
    expect(scanBaselineSource('src/api/y.js', content)).toEqual([
      { method: 'GET', path: '/api/export', source: 'src/api/y.js' },
    ])
  })

  it('reads request configs and streaming fetch calls', () => {
    const content = [
      "export const a = () => request({ url: '/alerts', method: 'get', params })",
      'export const b = (id) => request({ url: `/alerts/${id}/read`, method: "put" })',
      "const res = await fetch(`${streamBaseUrl()}/cognition/chat/stream`, { method: 'POST', body })",
    ].join('\n')
    expect(scanBaselineSource('src/api/x.js', content)).toEqual([
      { method: 'GET', path: '/alerts', source: 'src/api/x.js' },
      { method: 'PUT', path: '/alerts/{}/read', source: 'src/api/x.js' },
      { method: 'POST', path: '/cognition/chat/stream', source: 'src/api/x.js' },
    ])
  })
})

describe('computeCoverage', () => {
  const baseline = [
    { method: 'GET', path: '/alerts' },
    { method: 'PUT', path: '/alerts/{}/read' },
  ]
  const declared = scanDeclaredEndpoints(
    'src/domains/alerts/api/endpoints.ts',
    "import { endpoint } from '@/shared/lib/http'\nexport const e = {\nlist: endpoint('GET', '/alerts'),\nstats: endpoint('GET', '/alerts/statistics'),\nagain: endpoint('GET', '/alerts'),\n}",
  ).endpoints

  it('counts covered and missing baseline endpoints', () => {
    const report = computeCoverage(baseline, declared, [])
    expect(report.covered).toBe(1)
    expect(report.missing).toEqual([{ method: 'PUT', path: '/alerts/{}/read' }])
  })

  it('flags endpoints that are neither in the baseline nor registered as additions', () => {
    expect(computeCoverage(baseline, declared, []).undeclaredAdditions.map((e) => e.path)).toEqual([
      '/alerts/statistics',
    ])
    const registered = [{ method: 'GET', path: '/alerts/statistics', reason: 'full-scope alert counts' }]
    expect(computeCoverage(baseline, declared, registered).undeclaredAdditions).toEqual([])
  })

  it('flags duplicate declarations', () => {
    expect(computeCoverage(baseline, declared, []).duplicates.map((e) => e.path)).toEqual(['/alerts'])
  })
})

describe('scanDeclaredEndpoints', () => {
  it('reads the literal declaration form and normalises its parameters', () => {
    const file = 'src/domains/alerts/api/endpoints.ts'
    const scan = scanDeclaredEndpoints(
      file,
      "import { endpoint } from '../../../shared/lib/http'\nexport const e = { read: endpoint('PUT', '/alerts/{alertId}/read', { auth: true }) }",
    )
    expect(scan).toEqual({ endpoints: [{ method: 'PUT', path: '/alerts/{}/read', source: file }], unreadable: [] })
  })

  it.each([
    ['a template literal', "a: endpoint('GET', `/alerts/${id}`),"],
    ['a constant', "a: endpoint('GET', ALERTS),"],
    ['a lower-case method', "a: endpoint('get', '/alerts'),"],
    ['a path without a leading slash', "a: endpoint('GET', 'alerts'),"],
    ['a method from a variable', "a: endpoint(method, '/alerts'),"],
    // B0-审查-2 应修-E: concatenation used to count as the baseline prefix.
    ['concatenation', "a: endpoint('GET', '/admin/lifecycle/policies' + '/zz-secret'),"],
    ['spread arguments', 'a: endpoint(...args),'],
  ])('reports %s instead of skipping it', (_label, line) => {
    const source = `import { endpoint } from '@/shared/lib/http'\nexport const e = {\n${line}\n}`
    const scan = scanDeclaredEndpoints('x/endpoints.ts', source)
    expect(scan).toEqual({ endpoints: [], unreadable: [{ source: 'x/endpoints.ts', line: 3, text: line }] })
  })

  it('ignores identifiers that merely end in "endpoint" and unrelated properties of that name', () => {
    const scan = scanDeclaredEndpoints(
      'x/endpoints.ts',
      'const a = toEndpoint(x); const b = api.endpoint(y); const c = { endpoint: 1 }',
    )
    expect(scan).toEqual({ endpoints: [], unreadable: [] })
  })

  // B0-审查-2 应修-E: each of these escaped the text scan.
  it('never counts a declaration that only appears in a comment', () => {
    const scan = scanDeclaredEndpoints('x/endpoints.ts', "// endpoint('GET', '/alerts')\n/* endpoint('PUT', '/x') */")
    expect(scan).toEqual({ endpoints: [], unreadable: [] })
  })

  it('follows renamed imports, local aliases and namespace imports', () => {
    const source = [
      "import { endpoint as ep } from '@/shared/lib/http'",
      "import * as http from '@/shared/lib/http'",
      'const declare = ep',
      'export const e = {',
      "  a: ep('GET', '/totally-new-aliased'),",
      "  b: http.endpoint('POST', '/via-namespace'),",
      "  c: declare('DELETE', '/via-alias/{id}'),",
      '}',
    ].join('\n')
    expect(scanDeclaredEndpoints('x/endpoints.ts', source).endpoints.map((e) => `${e.method} ${e.path}`)).toEqual([
      'GET /totally-new-aliased',
      'POST /via-namespace',
      'DELETE /via-alias/{}',
    ])
  })

  // B0-审查-3 应修-5: every identifier called `endpoint` used to count, so B1's http module would fail G3.
  it('ignores identifiers called endpoint that are not the HTTP module export', () => {
    const source = [
      "import { endpoint as other } from '@/shared/lib/format'",
      'export function send(endpoint: { path: string }): string { return endpoint.path }',
      "export const endpoint = '/x'",
      'export const e = { endpoint, other: other() }',
    ].join('\n')
    expect(scanDeclaredEndpoints('src/pages/a/a.ts', source)).toEqual({ endpoints: [], unreadable: [] })
  })

  it('reports computed access on the HTTP namespace, which cannot be read statically', () => {
    const source = "import * as h from '@/shared/lib/http'\nexport const e = { a: h['endpoint']('GET', '/zz-hidden') }"
    expect(scanDeclaredEndpoints('x/endpoints.ts', source)).toEqual({
      endpoints: [],
      unreadable: [
        { source: 'x/endpoints.ts', line: 2, text: "export const e = { a: h['endpoint']('GET', '/zz-hidden') }" },
      ],
    })
  })

  // B0-审查-4 应修-5: an exported alias let another file declare endpoints the gate never saw.
  it('reports exported aliases, re-exports and dynamic imports of the HTTP module', () => {
    const source = [
      "import { endpoint } from '@/shared/lib/http'",
      'export const ep = endpoint',
      'const local = endpoint',
      'export { local }',
      "export { endpoint as e } from '@/shared/lib/http'",
      "export const later = async () => (await import('@/shared/lib/http')).endpoint('GET', '/zz-dyn')",
      "export const ok = local('GET', '/alerts')",
    ].join('\n')
    const scan = scanDeclaredEndpoints('src/domains/a/api/endpoints.ts', source)
    expect(scan.unreadable.map((entry) => entry.line)).toEqual([2, 4, 5, 6])
    expect(scan.endpoints.map((e) => `${e.method} ${e.path}`)).toEqual(['GET /alerts'])
  })

  // B0-审查-5 应修-4: these handed out `endpoint` under names the gate never saw.
  it('reports a star re-export of the HTTP module and the namespace used as a value', () => {
    const source = [
      "import * as http from '@/shared/lib/http'",
      "export * from '@/shared/lib/http'",
      'const { endpoint: ep } = http',
      'const h = http',
      'use(http)',
      'export { http }',
      "export const ok = http.endpoint('GET', '/alerts')",
      "export const other = http.send('/x')",
    ].join('\n')
    const scan = scanDeclaredEndpoints('src/domains/a/api/endpoints.ts', source)
    expect(scan.unreadable.map((entry) => entry.line)).toEqual([2, 3, 4, 5, 6])
    expect(scan.endpoints.map((e) => `${e.method} ${e.path}`)).toEqual(['GET /alerts'])
  })

  it('recognises the HTTP module by alias or relative path, and nothing else', () => {
    expect(isHttpModule('@/shared/lib/http', 'src/domains/a/api/endpoints.ts')).toBe(true)
    expect(isHttpModule('../../../shared/lib/http/endpoint', 'src/domains/a/api/endpoints.ts')).toBe(true)
    expect(isHttpModule('@/shared/lib/http-utils', 'src/domains/a/api/endpoints.ts')).toBe(false)
    expect(isHttpModule('./http', 'src/domains/a/api/endpoints.ts')).toBe(false)
  })

  it('reports endpoint used indirectly, e.g. passed to another function', () => {
    const source = "import { endpoint } from '@/shared/lib/http'\nexport const all = [['GET', '/x']].map(endpoint)"
    expect(scanDeclaredEndpoints('x/endpoints.ts', source).unreadable).toEqual([
      { source: 'x/endpoints.ts', line: 2, text: "export const all = [['GET', '/x']].map(endpoint)" },
    ])
  })
})
