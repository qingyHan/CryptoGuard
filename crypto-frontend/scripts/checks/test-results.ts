/**
 * Reads the JSON reports of Vitest and Playwright and lists every test that did not run. Skipping can
 * be spelled in endless ways (`it.skip`, `ctx.skip()`, `({ skip }) => skip()`, Playwright's skip and expected-failure helpers, …), but
 * the runner always knows the outcome, so this check does not depend on how the skip was written.
 */
import { z } from 'zod'

const vitestReportSchema = z.object({
  numTotalTests: z.number(),
  numPendingTests: z.number(),
  numTodoTests: z.number(),
  testResults: z.array(
    z.object({
      name: z.string(),
      assertionResults: z.array(z.object({ fullName: z.string(), status: z.string() })),
    }),
  ),
})

interface PlaywrightSuite {
  title: string
  specs?: { title: string; tests: { status: string; expectedStatus: string }[] }[] | undefined
  suites?: PlaywrightSuite[] | undefined
}
const playwrightSuiteSchema: z.ZodType<PlaywrightSuite> = z.lazy(() =>
  z.object({
    title: z.string(),
    specs: z
      .array(
        z.object({
          title: z.string(),
          tests: z.array(z.object({ status: z.string(), expectedStatus: z.string() })),
        }),
      )
      .optional(),
    suites: z.array(playwrightSuiteSchema).optional(),
  }),
)
const playwrightReportSchema = z.object({
  stats: z.object({ expected: z.number(), skipped: z.number(), unexpected: z.number(), flaky: z.number() }),
  suites: z.array(playwrightSuiteSchema),
})

export type ReportFormat = 'vitest' | 'playwright'

export interface RunSummary {
  total: number
  /** Titles of tests that were skipped, pending, left as to-do, or declared to be expected failures. */
  notRun: string[]
}

const RAN = new Set(['passed', 'failed'])

export function summarise(format: ReportFormat, report: unknown): RunSummary {
  if (format === 'vitest') {
    const parsed = vitestReportSchema.parse(report)
    const notRun = parsed.testResults.flatMap((file) =>
      file.assertionResults
        .filter((result) => !RAN.has(result.status))
        .map((result) => `${file.name} › ${result.fullName} (${result.status})`),
    )
    // The counters and the per-test statuses must agree; a mismatch means the report shape changed.
    if (notRun.length !== parsed.numPendingTests + parsed.numTodoTests) {
      throw new Error('Vitest report: the pending and to-do counters do not match the per-test statuses.')
    }
    return { total: parsed.numTotalTests, notRun }
  }
  const parsed = playwrightReportSchema.parse(report)
  const notRun: string[] = []
  let skippedCount = 0
  const visit = (suite: PlaywrightSuite, path: string[]): void => {
    for (const spec of suite.specs ?? []) {
      for (const test of spec.tests) {
        const title = [...path, spec.title].join(' › ')
        if (test.status === 'skipped') skippedCount += 1
        if (test.status !== 'expected' && test.status !== 'unexpected' && test.status !== 'flaky') {
          notRun.push(`${title} (${test.status})`)
        } else if (test.expectedStatus !== 'passed') {
          // Playwright's expected-failure mode reports a failing assertion as "expected" (B0-审查-4 应修-2).
          notRun.push(`${title} (expected to ${test.expectedStatus === 'failed' ? 'fail' : test.expectedStatus})`)
        }
      }
    }
    for (const child of suite.suites ?? []) visit(child, [...path, child.title])
  }
  for (const suite of parsed.suites) visit(suite, [suite.title])
  if (skippedCount !== parsed.stats.skipped) {
    throw new Error('Playwright report: the skipped counter does not match the per-test statuses.')
  }
  const { expected, skipped, unexpected, flaky } = parsed.stats
  return { total: expected + skipped + unexpected + flaky, notRun }
}
