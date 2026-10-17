/**
 * Run after `npm run build`. The deployed bundle must not ship source maps, references to them,
 * or anything that looks like a credential (05 §9). Third-party console calls inside React are
 * expected; our own code is kept free of console by Oxlint.
 */
import { readdirSync, readFileSync } from 'node:fs'
import { join, relative } from 'node:path'

import { PROJECT_ROOT, listFiles, readProjectFile } from '../lib/files.ts'
import { builtClasses, scriptCandidates, styleCandidates } from './class-candidates.ts'

const DIST = join(PROJECT_ROOT, 'dist')
const CHECKS: { problem: string; test: (path: string, text: string) => boolean }[] = [
  { problem: 'source map file', test: (path) => path.endsWith('.map') },
  { problem: 'source map reference', test: (_path, text) => text.includes('sourceMappingURL=') },
  { problem: 'JWT-shaped string', test: (_path, text) => /eyJ[\w-]{10,}\.eyJ[\w-]{10,}\./.test(text) },
  { problem: 'private key', test: (_path, text) => text.includes('PRIVATE KEY-----') },
]

const files = readdirSync(DIST, { recursive: true, withFileTypes: true })
  .filter((entry) => entry.isFile() && !entry.name.endsWith('.gz') && !entry.name.endsWith('.woff2'))
  .map((entry) => join(entry.parentPath, entry.name))

const problems = files.flatMap((path) => {
  const text = readFileSync(path, 'utf8')
  return CHECKS.filter((check) => check.test(path, text)).map(
    (check) => `${relative(PROJECT_ROOT, path)}: ${check.problem}`,
  )
})

// Every utility in the shipped stylesheet must come from shipped code. Tailwind generates a class for
// any candidate it finds while scanning; if it ever scans tests or gate fixtures again, the forbidden
// class names they quote (text-warning, [color:crimson], …) would ship as real CSS.
// Whole candidates, the way Tailwind reads them (class-candidates.ts), so `.text-warning` is not
// excused by the `text-warning-fg` in some class string (B0-审查-4 建议-1).
const shippedSources = [...listFiles('src', ['.ts', '.tsx', '.css']), 'index.html'].filter(
  (path) => !/\.test\.tsx?$/.test(path) && !path.startsWith('src/testing/'),
)
const shippedTokens = new Set<string>()
for (const path of shippedSources) {
  const candidates = (path.endsWith('.css') ? styleCandidates : scriptCandidates)(readProjectFile(path))
  for (const candidate of candidates) shippedTokens.add(candidate)
}
for (const path of files.filter((file) => file.endsWith('.css'))) {
  for (const name of builtClasses(readFileSync(path, 'utf8'))) {
    if (!shippedTokens.has(name)) {
      problems.push(`${relative(PROJECT_ROOT, path)}: class .${name} does not come from shipped code`)
    }
  }
}
if (problems.length > 0) {
  console.error(problems.join('\n'))
  process.exit(1)
}
console.log(`dist/ is clean (${files.length} files checked).`)
