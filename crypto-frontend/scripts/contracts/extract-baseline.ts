/**
 * Regenerates contracts/baseline-endpoints.json from the Vue baseline's API layer.
 *   node scripts/contracts/extract-baseline.ts              # reads git commit b45fea30
 *   node scripts/contracts/extract-baseline.ts <src/api dir> # reads a checked-out copy
 */
import { execFileSync } from 'node:child_process'
import { readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

import { PROJECT_ROOT } from '../lib/files.ts'
import { endpointKey, scanBaselineSource, type LocatedEndpoint } from './endpoint-scan.ts'

const BASELINE_COMMIT = 'b45fea30'
const directory = process.argv[2]

const git = (...args: string[]): string => execFileSync('git', args, { cwd: PROJECT_ROOT, encoding: 'utf8' })

function baselineFiles(): [string, string][] {
  if (directory !== undefined) {
    return readdirSync(directory)
      .filter((name) => name.endsWith('.js') && !name.includes('.test.'))
      .map((name) => [`src/api/${name}`, readFileSync(join(directory, name), 'utf8')])
  }
  return git('ls-tree', '--name-only', `${BASELINE_COMMIT}:crypto-frontend/src/api`)
    .split('\n')
    .filter((name) => name.endsWith('.js') && !name.includes('.test.'))
    .map((name) => [`src/api/${name}`, git('show', `${BASELINE_COMMIT}:crypto-frontend/src/api/${name}`)])
}

const unique = new Map<string, LocatedEndpoint>()
for (const [source, content] of baselineFiles()) {
  for (const endpoint of scanBaselineSource(source, content)) {
    if (!unique.has(endpointKey(endpoint))) unique.set(endpointKey(endpoint), endpoint)
  }
}
const byPathThenMethod = (a: LocatedEndpoint, b: LocatedEndpoint): number => {
  const byPath = a.path.localeCompare(b.path)
  return byPath === 0 ? a.method.localeCompare(b.method) : byPath
}
const endpoints = [...unique.values()].toSorted(byPathThenMethod)
const output = {
  description: 'Every backend endpoint called by the Vue baseline frontend. The rebuild must declare each one.',
  baselineCommit: BASELINE_COMMIT,
  count: endpoints.length,
  endpoints,
}
writeFileSync(join(PROJECT_ROOT, 'contracts', 'baseline-endpoints.json'), `${JSON.stringify(output, null, 2)}\n`)
console.log(`Wrote ${endpoints.length} baseline endpoints.`)
