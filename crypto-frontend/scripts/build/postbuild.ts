/**
 * Runs after `vite build`:
 * 1. moves the build manifest out of dist/, so the deployed site does not publish its own file map;
 * 2. writes a .gz next to every compressible file, so Nginx (gzip_static on) serves maximum-compression
 *    files instead of compressing on the fly at its default level 1.
 */
import { mkdirSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { join, relative } from 'node:path'
import { gzipSync } from 'node:zlib'

import { PROJECT_ROOT } from '../lib/files.ts'
import { readJson } from '../lib/json.ts'
import { budgetsSchema } from '../perf/bundle-budget.ts'
import { BUILD_REPORT_DIR, COMPRESSIBLE, GZIP_LEVEL, MANIFEST_PATH, compressedPath } from './compression.ts'

const DIST = join(PROJECT_ROOT, 'dist')
mkdirSync(join(PROJECT_ROOT, BUILD_REPORT_DIR), { recursive: true })
renameSync(join(DIST, '.vite', 'manifest.json'), join(PROJECT_ROOT, MANIFEST_PATH))
rmSync(join(DIST, '.vite'), { recursive: true })
const { compression } = readJson('perf-budgets.json', budgetsSchema)
if (compression.level !== GZIP_LEVEL) {
  throw new Error(
    `perf-budgets.json measures gzip level ${compression.level}, but the build writes level ${GZIP_LEVEL}.`,
  )
}

const files = readdirSync(DIST, { recursive: true, withFileTypes: true })
  .filter((entry) => entry.isFile() && COMPRESSIBLE.test(entry.name))
  .map((entry) => join(entry.parentPath, entry.name))

for (const path of files) {
  writeFileSync(compressedPath(path), gzipSync(readFileSync(path), { level: GZIP_LEVEL }))
}
console.log(
  `Moved the manifest to ${MANIFEST_PATH}. Precompressed ${files.length} file(s) in ${relative(PROJECT_ROOT, DIST)}/ at gzip level ${GZIP_LEVEL}.`,
)
