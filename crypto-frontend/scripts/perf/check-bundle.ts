/** G6: fails when the production build exceeds a transfer-size budget. Run after `npm run build`. */
import { existsSync, statSync } from 'node:fs'
import { join } from 'node:path'

import { PROJECT_ROOT } from '../lib/files.ts'
import { readJson } from '../lib/json.ts'
import { COMPRESSIBLE, MANIFEST_PATH, compressedPath } from '../build/compression.ts'
import { budgetsSchema, evaluateBudgets, manifestSchema } from './bundle-budget.ts'

const DIST = join(PROJECT_ROOT, 'dist')
const manifest = readJson(MANIFEST_PATH, manifestSchema)
const budgets = readJson('perf-budgets.json', budgetsSchema)

/**
 * What the browser downloads, in KB (1 KB = 1000 bytes, as the budgets in 02 §8 are written): the
 * precompressed file Nginx serves, or the file itself if it is already compressed.
 */
const KB = 1000
function transferKb(file: string): number {
  if (!COMPRESSIBLE.test(file)) return statSync(join(DIST, file)).size / KB
  const compressed = join(DIST, compressedPath(file))
  if (!existsSync(compressed)) {
    throw new Error(`${compressed} is missing: run \`npm run build\`, which precompresses the output.`)
  }
  return statSync(compressed).size / KB
}

const results = evaluateBudgets(manifest, budgets, transferKb)
let failed = false
console.log(
  `Transfer sizes (${budgets.compression.algorithm} level ${budgets.compression.level}, as served by Nginx gzip_static):`,
)
for (const result of results) {
  const over = result.sizeKb > result.budgetKb
  failed ||= over
  console.log(
    `${over ? 'OVER' : 'ok  '}  ${result.name.padEnd(60)} ${result.sizeKb.toFixed(1).padStart(7)} KB / ${result.budgetKb} KB`,
  )
}
if (failed) process.exit(1)
