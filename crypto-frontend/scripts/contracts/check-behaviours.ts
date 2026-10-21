/**
 * Contract gate for behaviours: every numbered behaviour in section 7 of the domain contracts
 * (docs/frontend-rebuild/domains) whose prefix is in contracts/behaviour-scope.json must be cited by a
 * test under tests/, and tests may cite only behaviours that exist. A behaviour changed on purpose is
 * cited as its new behaviour, [B-D7-01→M<n>].
 *   node scripts/contracts/check-behaviours.ts
 */
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'

import { listFiles, PROJECT_ROOT, readProjectFile } from '../lib/files.ts'
import { checkBehaviourMap, citedBehaviours, declaredBehaviours } from './behaviour-map.ts'

const DOMAINS = join(PROJECT_ROOT, '..', 'docs', 'frontend-rebuild', 'domains')

const declared = readdirSync(DOMAINS)
  .filter((name) => name.endsWith('.md'))
  .flatMap((name) => declaredBehaviours(readFileSync(join(DOMAINS, name), 'utf8')))

const scopeFile: unknown = JSON.parse(readProjectFile('contracts/behaviour-scope.json'))
const scope =
  typeof scopeFile === 'object' && scopeFile !== null && 'prefixes' in scopeFile && Array.isArray(scopeFile.prefixes)
    ? scopeFile.prefixes.filter((prefix): prefix is string => typeof prefix === 'string')
    : undefined
if (scope === undefined) throw new Error('contracts/behaviour-scope.json must hold { "prefixes": [ … ] }.')

const citations = new Map(
  listFiles('tests', ['.ts', '.tsx']).map((path) => [path, citedBehaviours(readProjectFile(path))] as const),
)

const problems = checkBehaviourMap({ declared, scope, citations })
if (problems.length > 0) {
  for (const problem of problems) console.error(problem)
  process.exit(1)
}
const inScope = declared.filter(({ id }) => scope.some((prefix) => id.startsWith(`${prefix}-`)))
const changed = inScope.filter(({ changedBy }) => changedBy !== undefined).length
console.log(
  `Behaviour map holds: ${String(inScope.length)} of ${String(declared.length)} contract behaviours in scope, each cited by a test (${String(changed)} changed on purpose, cited as their new behaviour).`,
)
