/**
 * Contract gate: every endpoint the Vue baseline called must be declared in
 * src/domains/<domain>/api/endpoints.ts, or be retired with a reason and a decision in
 * contracts/retired-endpoints.json. New endpoints need an entry with a reason in
 * contracts/additional-endpoints.json. Every declared endpoint must also exist in the backend:
 * contracts/backend-endpoints.json is the controllers' own list, kept current by the backend's
 * EndpointInventoryTest (FR-32).
 *   node scripts/contracts/check-endpoints.ts           # report progress; fail on unregistered or duplicate endpoints
 *   node scripts/contracts/check-endpoints.ts --strict  # additionally fail while any baseline endpoint is neither declared nor retired
 */
import { z } from 'zod'

import { listFiles, readProjectFile } from '../lib/files.ts'
import { readJson } from '../lib/json.ts'
import {
  additionalEndpointSchema,
  computeCoverage,
  missingFromBackend,
  retiredEndpointSchema,
} from './endpoint-coverage.ts'
import { endpointRefSchema, scanDeclaredEndpoints } from './endpoint-scan.ts'

const strict = process.argv.includes('--strict')

const baseline = readJson(
  'contracts/baseline-endpoints.json',
  z.object({ endpoints: z.array(endpointRefSchema) }),
).endpoints
const additions = readJson(
  'contracts/additional-endpoints.json',
  z.object({ endpoints: z.array(additionalEndpointSchema) }),
).endpoints
const backend = readJson(
  'contracts/backend-endpoints.json',
  z.object({ endpoints: z.array(endpointRefSchema) }),
).endpoints
const retirements = readJson(
  'contracts/retired-endpoints.json',
  z.object({ endpoints: z.array(retiredEndpointSchema) }),
).endpoints
// Every production module is parsed, so a declaration outside endpoints.ts is found rather than ignored.
const DECLARATION_FILE = /^src\/domains\/[^/]+\/api\/endpoints\.ts$/
// The HTTP module defines `endpoint` itself and is not a place to declare endpoints.
const productionModules = listFiles('src', ['.ts', '.tsx']).filter(
  (path) => !path.startsWith('src/shared/lib/http/') && path !== 'src/app/route-tree.gen.ts',
)
const scans = productionModules.map((path) => scanDeclaredEndpoints(path, readProjectFile(path)))
const declared = scans.flatMap((scan) => scan.endpoints).filter((endpoint) => DECLARATION_FILE.test(endpoint.source))

const report = computeCoverage(baseline, declared, additions, retirements)
let failed = false

for (const { source, method, path } of scans.flatMap((scan) => scan.endpoints)) {
  if (DECLARATION_FILE.test(source)) continue
  console.error(`${source}: ${method} ${path} is declared outside src/domains/<domain>/api/endpoints.ts`)
  failed = true
}
for (const { source, line, text } of scans.flatMap((scan) => scan.unreadable)) {
  console.error(`${source}:${line} cannot be read; write endpoint('METHOD', '/literal/{param}'): ${text}`)
  failed = true
}

console.log(
  `Baseline endpoints declared: ${String(report.covered)}/${String(report.total)}, retired with a reason: ${String(report.retired)}`,
)
for (const endpoint of report.misretired) {
  console.error(
    `retired but declared, or not in the baseline: ${endpoint.method} ${endpoint.path} (${endpoint.decision})`,
  )
  failed = true
}
for (const endpoint of report.duplicates) {
  console.error(`duplicate declaration: ${endpoint.method} ${endpoint.path} (${endpoint.source})`)
  failed = true
}
for (const endpoint of report.undeclaredAdditions) {
  console.error(
    `not in baseline and not registered in contracts/additional-endpoints.json: ${endpoint.method} ${endpoint.path} (${endpoint.source})`,
  )
  failed = true
}
for (const endpoint of missingFromBackend(declared, backend)) {
  console.error(
    `declared but the backend has no such endpoint (contracts/backend-endpoints.json): ${endpoint.method} ${endpoint.path} (${endpoint.source})`,
  )
  failed = true
}
if (strict && report.missing.length > 0) {
  for (const endpoint of report.missing) console.error(`missing: ${endpoint.method} ${endpoint.path}`)
  failed = true
}
if (failed) process.exit(1)
