import { listFiles, readProjectFile } from '../lib/files.ts'
import {
  countTests,
  findFixtureProblems,
  findImportProblems,
  findTestsWithoutAssertions,
  unguardedTestProblems,
} from './e2e-assertions.ts'

// playwright.config.ts runs only *.spec.ts (testMatch); a test anywhere else would silently not run.
const SPEC = /\.spec\.ts$/
const GUARDED_TEST = 'tests/e2e/fixtures.ts'
const files = listFiles('tests/e2e', ['.ts'])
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
  // Any module of the project could hand out an unguarded test, so all of them are read.
  ...['tests', 'src', 'scripts']
    .flatMap((directory) => listFiles(directory, ['.ts', '.tsx']))
    .filter((file) => file !== GUARDED_TEST)
    .flatMap((file) =>
      unguardedTestProblems(readProjectFile(file), file).map(
        (line) => `${file}:${line}  take test from ${GUARDED_TEST} and keep its resultGuard fixture`,
      ),
    ),
]
if (problems.length > 0) {
  console.error(problems.join('\n'))
  console.error(`\n${problems.length} end-to-end problem(s).`)
  process.exit(1)
}
console.log(`Every end-to-end test asserts (${specs.length} spec file(s)).`)
