import { listFiles, readProjectFile } from '../lib/files.ts'
import { countTests, findFixtureProblems, findImportProblems, findTestsWithoutAssertions } from './e2e-assertions.ts'

// playwright.config.ts runs only *.spec.ts (testMatch); a test anywhere else would silently not run.
const SPEC = /\.spec\.ts$/
const files = listFiles('e2e', ['.ts'])
const specs = files.filter((file) => SPEC.test(file))
const problems = [
  ...specs.flatMap((file) => {
    const source = readProjectFile(file)
    return [
      ...findImportProblems(source).map(({ line, problem }) => `${file}:${line}  ${problem}`),
      ...findTestsWithoutAssertions(source).map(
        ({ title, line }) => `${file}:${line}  "${title}" makes no assertion (expect(...).matcher(...))`,
      ),
    ]
  }),
  ...files
    .filter((file) => !SPEC.test(file) && countTests(readProjectFile(file)) > 0)
    .map((file) => `${file}  declares tests but is not a *.spec.ts file, so Playwright never runs it`),
  ...files
    .filter((file) => !SPEC.test(file))
    .flatMap((file) =>
      findFixtureProblems(readProjectFile(file)).map(({ line, problem }) => `${file}:${line}  ${problem}`),
    ),
]
if (problems.length > 0) {
  console.error(problems.join('\n'))
  console.error(`\n${problems.length} end-to-end problem(s).`)
  process.exit(1)
}
console.log(`Every end-to-end test asserts (${specs.length} spec file(s)).`)
