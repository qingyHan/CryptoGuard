/**
 * Fails when the last Vitest or Playwright run skipped any test (05 §6.2 红线 2), whatever the spelling.
 *   node scripts/checks/check-test-results.ts vitest       # after `vitest run`
 *   node scripts/checks/check-test-results.ts playwright   # after `playwright test`
 * The report is deleted once read, so a later run that fails to write one cannot pass on stale results.
 */
import { existsSync, readFileSync, rmSync } from 'node:fs'
import { join } from 'node:path'

import { PROJECT_ROOT } from '../lib/files.ts'
import { summarise, type ReportFormat } from './test-results.ts'

const REPORTS: Record<ReportFormat, string> = {
  vitest: 'test-reports/vitest.json',
  playwright: 'test-reports/playwright.json',
}

const format = process.argv[2]
if (format !== 'vitest' && format !== 'playwright') {
  console.error('usage: check-test-results.ts vitest|playwright')
  process.exit(2)
}
const path = join(PROJECT_ROOT, REPORTS[format])
if (!existsSync(path)) {
  console.error(`${REPORTS[format]} is missing: the ${format} run did not write its JSON report.`)
  process.exit(1)
}
const report: unknown = JSON.parse(readFileSync(path, 'utf8'))
rmSync(path)
const { total, notRun } = summarise(format, report)
if (total === 0) {
  console.error(`The ${format} run reported no tests at all.`)
  process.exit(1)
}
if (notRun.length > 0) {
  console.error(notRun.join('\n'))
  console.error(
    `\n${notRun.length} ${format} test(s) did not run. Tests may not be skipped, focused away or left as to-do.`,
  )
  process.exit(1)
}
console.log(`All ${total} ${format} test(s) ran.`)
