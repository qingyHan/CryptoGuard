import { describe, expect, it } from 'vitest'
import type { z } from 'zod'

import { evaluateBudgets, type Budgets, type manifestSchema } from '../../../scripts/perf/bundle-budget.ts'

type Manifest = z.infer<typeof manifestSchema>

// Shaped like a real Vite manifest with TanStack Router's automatic code splitting.
const manifest: Manifest = {
  'index.html': {
    file: 'entry.js',
    isEntry: true,
    imports: ['_vendor'],
    dynamicImports: ['src/routes/market.tsx?tsr-split=component'],
    css: ['entry.css'],
    assets: ['latin.woff2', 'logo.svg'],
  },
  _vendor: { file: 'vendor.js', css: ['vendor.css'] },
  'src/routes/market.tsx?tsr-split=component': {
    file: 'market.js',
    isDynamicEntry: true,
    imports: ['_vendor', '_table'],
    dynamicImports: ['src/domains/market/ui/CandleChart.tsx'],
  },
  _table: { file: 'table.js' },
  'src/domains/market/ui/CandleChart.tsx': { file: 'chart.js', isDynamicEntry: true, imports: ['_table'] },
}
const sizes: Record<string, number> = {
  'entry.js': 40,
  'vendor.js': 60,
  'entry.css': 10,
  'vendor.css': 4,
  'latin.woff2': 88,
  'market.js': 30,
  'table.js': 20,
  'chart.js': 70,
}
const size = (file: string): number => {
  const value = sizes[file]
  if (value === undefined) throw new Error(`unexpected file measured: ${file}`)
  return value
}
const budgets: Budgets = {
  description: 'fixture',
  compression: { algorithm: 'gzip', level: 9 },
  initial: { js: 120, css: 24 },
  fontFile: 96,
  lazyChunk: 100,
  routes: {},
}
const byName = (results: ReturnType<typeof evaluateBudgets>): Record<string, [number, number]> =>
  Object.fromEntries(results.map((result) => [result.name, [result.sizeKb, result.budgetKb]]))

describe('evaluateBudgets', () => {
  it('counts the entry with its static imports and their stylesheets as the initial load, but not lazy chunks', () => {
    const results = byName(evaluateBudgets(manifest, budgets, size))
    expect(results['initial JS']).toEqual([100, 120])
    expect(results['initial CSS']).toEqual([14, 24])
  })

  it('measures each font file on its own and ignores other assets', () => {
    const fonts = evaluateBudgets(manifest, budgets, size).filter((result) => result.name.startsWith('font'))
    expect(fonts).toEqual([{ name: 'font latin.woff2', sizeKb: 88, budgetKb: 96 }])
  })

  it('charges a lazy chunk for the static imports it adds beyond the initial load, and its dynamic imports separately', () => {
    const results = byName(evaluateBudgets(manifest, budgets, size))
    // market + table; vendor is already loaded; the chart is its own lazy chunk.
    expect(results['lazy src/routes/market.tsx?tsr-split=component']).toEqual([50, 100])
    // chart + table: table is shared with the route but not part of the initial load.
    expect(results['lazy src/domains/market/ui/CandleChart.tsx']).toEqual([90, 100])
  })

  it('checks a route budget against its first screen (initial + route chunks, without lazy charts), keyed by route file', () => {
    const results = byName(evaluateBudgets(manifest, { ...budgets, routes: { 'market.tsx': 160 } }, size))
    expect(results['route market.tsx (first screen)']).toEqual([150, 160])
  })

  it('counts the layout routes a page renders inside as part of its first screen', () => {
    const nested: Manifest = {
      ...manifest,
      'src/routes/_workspace.tsx?tsr-split=component': {
        file: 'shell.js',
        isDynamicEntry: true,
        imports: ['_vendor', '_table'],
      },
      'src/routes/_workspace/settings.tsx?tsr-split=component': {
        file: 'settings.js',
        isDynamicEntry: true,
        imports: ['_table'],
      },
    }
    const nestedSizes: Record<string, number> = { ...sizes, 'shell.js': 25, 'settings.js': 5 }
    const results = byName(
      evaluateBudgets(nested, { ...budgets, routes: { '_workspace/settings.tsx': 200 } }, (file) => {
        const value = nestedSizes[file]
        if (value === undefined) throw new Error(`unexpected file measured: ${file}`)
        return value
      }),
    )
    // initial (entry 40 + vendor 60) + shell 25 + settings 5 + table 20, the shared import counted once.
    expect(results['route _workspace/settings.tsx (first screen)']).toEqual([150, 200])
  })

  it('refuses a route budget that matches no route chunk, instead of silently ignoring it', () => {
    expect(() => evaluateBudgets(manifest, { ...budgets, routes: { 'markets.tsx': 230 } }, size)).toThrow(
      'perf-budgets.json names route "markets.tsx", but the build has no lazy chunk for src/routes/markets.tsx.',
    )
  })

  it('rejects a manifest without an entry', () => {
    expect(() => evaluateBudgets({}, budgets, size)).toThrow('The build manifest has no entry chunk.')
  })
})
