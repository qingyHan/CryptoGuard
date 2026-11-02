/**
 * Evaluates a Vite build manifest against transfer-size budgets (docs/frontend-rebuild/02 §8).
 * Sizes are the bytes a browser actually downloads: the precompressed .gz file that Nginx serves
 * with gzip_static for text assets, the raw file for already-compressed assets such as woff2.
 */
import { z } from 'zod'

const manifestChunkSchema = z.object({
  file: z.string(),
  src: z.string().optional(),
  isEntry: z.boolean().optional(),
  isDynamicEntry: z.boolean().optional(),
  imports: z.array(z.string()).optional(),
  /** Recorded for completeness; dynamic imports are separate lazy chunks with their own budget. */
  dynamicImports: z.array(z.string()).optional(),
  css: z.array(z.string()).optional(),
  assets: z.array(z.string()).optional(),
})
export const manifestSchema = z.record(z.string(), manifestChunkSchema)
type Manifest = z.infer<typeof manifestSchema>

const kb = z.number().positive()
export const budgetsSchema = z.object({
  description: z.string(),
  compression: z.object({ algorithm: z.literal('gzip'), level: z.number().int().min(1).max(9) }),
  initial: z.object({ js: kb, css: kb }),
  /** Every font file, measured individually: the browser downloads only the subsets a page uses. */
  fontFile: kb,
  /**
   * Any chunk loaded on demand, measured with the static imports it pulls in beyond the initial load.
   * Chunks it imports dynamically (charts, editors) are dynamic entries themselves and measured separately.
   */
  lazyChunk: kb,
  /**
   * Route file under src/routes (e.g. "index.tsx", "_workspace/settings.tsx") → budget for the first
   * screen of that route: initial JS plus the chunks of the route and of the layout routes around it
   * ("_workspace.tsx"), with their static imports. Charts and
   * other code the route imports dynamically are excluded (02 §8) and held to `lazyChunk` instead.
   */
  routes: z.record(z.string(), kb),
})
export type Budgets = z.infer<typeof budgetsSchema>

export interface BudgetResult {
  name: string
  sizeKb: number
  budgetKb: number
}

const ROUTE_CHUNK = /^src\/routes\/(.+\.tsx)\?tsr-split=/

/** The layout route files a route renders inside: `a/b/c.tsx` → `a.tsx`, `a/b.tsx`. */
function layoutsOf(route: string): string[] {
  const segments = route.replace(/\.tsx$/, '').split('/')
  return segments.slice(0, -1).map((_, index) => `${segments.slice(0, index + 1).join('/')}.tsx`)
}

/** A chunk together with everything it imports statically. */
function closure(manifest: Manifest, roots: Iterable<string>): Set<string> {
  const seen = new Set<string>()
  const pending = [...roots]
  for (let key = pending.pop(); key !== undefined; key = pending.pop()) {
    if (seen.has(key)) continue
    seen.add(key)
    const chunk = manifest[key]
    pending.push(...(chunk?.imports ?? []))
  }
  return seen
}

export function evaluateBudgets(
  manifest: Manifest,
  budgets: Budgets,
  transferKb: (file: string) => number,
): BudgetResult[] {
  const entryKey = Object.keys(manifest).find((key) => manifest[key]?.isEntry === true)
  if (entryKey === undefined) throw new Error('The build manifest has no entry chunk.')

  const jsOf = (keys: Iterable<string>): Set<string> =>
    new Set([...keys].flatMap((key) => (manifest[key] === undefined ? [] : [manifest[key].file])))
  const sum = (files: Iterable<string>): number => [...files].reduce((total, file) => total + transferKb(file), 0)

  const initialKeys = closure(manifest, [entryKey])
  const initialJs = jsOf(initialKeys)
  const initialJsKb = sum(initialJs)
  const initialCss = new Set([...initialKeys].flatMap((key) => manifest[key]?.css ?? []))
  const results: BudgetResult[] = [
    { name: 'initial JS', sizeKb: initialJsKb, budgetKb: budgets.initial.js },
    { name: 'initial CSS', sizeKb: sum(initialCss), budgetKb: budgets.initial.css },
  ]

  const fonts = new Set(
    Object.values(manifest)
      .flatMap((chunk) => chunk.assets ?? [])
      .filter((file) => file.endsWith('.woff2')),
  )
  for (const font of [...fonts].toSorted()) {
    results.push({ name: `font ${font}`, sizeKb: transferKb(font), budgetKb: budgets.fontFile })
  }

  const onDemand = (roots: Iterable<string>): number =>
    sum([...jsOf(closure(manifest, roots))].filter((file) => !initialJs.has(file)))

  const routeChunks = new Map<string, string[]>()
  for (const [key, chunk] of Object.entries(manifest)) {
    if (chunk.isDynamicEntry !== true) continue
    results.push({ name: `lazy ${key}`, sizeKb: onDemand([key]), budgetKb: budgets.lazyChunk })
    const route = ROUTE_CHUNK.exec(key)?.[1]
    if (route !== undefined) routeChunks.set(route, [...(routeChunks.get(route) ?? []), key])
  }
  for (const [route, budgetKb] of Object.entries(budgets.routes)) {
    const chunks = routeChunks.get(route)
    if (chunks === undefined) {
      throw new Error(
        `perf-budgets.json names route "${route}", but the build has no lazy chunk for src/routes/${route}.`,
      )
    }
    const layoutChunks = layoutsOf(route).flatMap((layout) => routeChunks.get(layout) ?? [])
    results.push({
      name: `route ${route} (first screen)`,
      sizeKb: initialJsKb + onDemand([...layoutChunks, ...chunks]),
      budgetKb,
    })
  }
  return results
}
