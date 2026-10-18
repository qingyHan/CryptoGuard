import { execFileSync } from 'node:child_process'
import { readdirSync } from 'node:fs'

import { PROJECT_ROOT, listFiles, listFilesWhere, readProjectFile } from '../lib/files.ts'
import { AST_RED_LINE_RULES, STRUCTURAL_DESCRIPTIONS, findAstViolations } from './ast-red-line-rules.ts'
import { RED_LINE_RULES, findViolations, type Violation } from './red-line-rules.ts'
import { TEST_TAMPERING, findTestTamperingViolations } from './test-tampering.ts'

const SCANNED_DIRECTORIES = ['src', 'scripts', 'tests', 'public']
const EXTENSIONS = ['.ts', '.tsx', '.css', '.js', '.jsx', '.mjs', '.cjs', '.html', '.svg']
// Project-root files: index.html and tool configuration.
const ROOT_FILES = readdirSync(PROJECT_ROOT).filter((name) => EXTENSIONS.some((extension) => name.endsWith(extension)))
// The rule definitions necessarily contain the patterns they look for; only the comment rule, whose
// pattern they do not contain in a comment, applies to them.
const SELF = new Set([
  'scripts/checks/red-line-rules.ts',
  'tests/scripts/checks/red-line-rules.test.ts',
  'scripts/checks/ast-red-line-rules.ts',
  'tests/scripts/checks/ast-red-line-rules.test.ts',
])

const files = [...ROOT_FILES, ...SCANNED_DIRECTORIES.flatMap((directory) => listFiles(directory, EXTENSIONS))].filter(
  (path) => !SELF.has(path) && path !== 'src/app/route-tree.gen.ts',
)

// Lint configuration lives in exactly one place. Oxlint picks up nested configs automatically and they
// do not inherit the root rules, so one stray file would silently switch the type-aware rules off.
const LINT_CONFIG = /^(\.oxlintrc(\.json)?|oxlint\.config\..+|\.eslintrc(\..+)?|eslint\.config\..+)$/
const strayLintConfigs: Violation[] = listFilesWhere('.', (name) => LINT_CONFIG.test(name))
  .filter((path) => path !== '.oxlintrc.json')
  .map((path) => ({
    rule: 'single-lint-config',
    path,
    line: 1,
    text: 'lint configuration outside the project root',
  }))

// Oxlint and knip skip whatever Git ignores, so an ignore file is another way to switch checks off.
// Only the project's own ignore files may exist; Husky manages .husky/_.
const IGNORE_FILE = /^\.(gitignore|ignore|oxlintignore|eslintignore|prettierignore)$/
const ALLOWED_IGNORE_FILES = new Set(['.gitignore', '.prettierignore', '.husky/_/.gitignore'])
const strayIgnoreFiles: Violation[] = listFilesWhere('.', (name) => IGNORE_FILE.test(name))
  .filter((path) => !ALLOWED_IGNORE_FILES.has(path))
  .map((path) => ({ rule: 'single-lint-config', path, line: 1, text: 'ignore file outside the project root' }))

// Every source file must be visible to Git, and therefore to the linters. This also catches an ignore
// rule inherited from the repository root, whose `build/` and `.*/` patterns would hide scripts/build/ and .husky/.
const SOURCE_ROOTS = ['src', 'scripts', 'tests', 'public', 'design', 'contracts', '.husky']
let ignoredSources: Violation[]
try {
  // Untracked files that are ignored, and tracked files that an ignore rule matches all the same:
  // Oxlint skips both.
  const list = (mode: string): string[] =>
    execFileSync('git', ['ls-files', mode, '--ignored', '--exclude-standard', '--', ...SOURCE_ROOTS], {
      cwd: PROJECT_ROOT,
      encoding: 'utf8',
    }).split('\n')
  ignoredSources = [...new Set([...list('--others'), ...list('--cached')])]
    .filter((path) => path !== '' && !path.startsWith('.husky/_/'))
    .map((path) => ({ rule: 'sources-visible-to-git', path, line: 1, text: 'source file ignored by Git' }))
} catch {
  console.error('check:red-lines needs a Git checkout to confirm that no source file is ignored.')
  process.exit(1)
}

// The line rule and the syntax rule of one id may both catch the same line; report it once.
const unique = new Map<string, Violation>()
for (const violation of [
  ...strayLintConfigs,
  ...strayIgnoreFiles,
  ...ignoredSources,
  ...[...SELF].flatMap((path) =>
    findViolations(
      path,
      readProjectFile(path),
      RED_LINE_RULES.filter((rule) => rule.id === 'no-process-markers'),
    ),
  ),
  ...files.flatMap((path) => {
    const content = readProjectFile(path)
    if (!/\.tsx?$/.test(path)) return findViolations(path, content)
    return [
      ...findViolations(path, content),
      ...findAstViolations(path, content),
      ...findTestTamperingViolations(path, content),
    ]
  }),
]) {
  unique.set(`${violation.rule}:${violation.path}:${violation.line}`, violation)
}
const violations = [...unique.values()]

if (violations.length > 0) {
  const descriptions = new Map([
    ...RED_LINE_RULES.map((rule): [string, string] => [rule.id, rule.description]),
    ...AST_RED_LINE_RULES.map((rule): [string, string] => [rule.id, rule.description]),
    ...Object.entries(STRUCTURAL_DESCRIPTIONS),
    [TEST_TAMPERING.id, TEST_TAMPERING.description],
    [
      'single-lint-config',
      'Only the root .oxlintrc.json and the project ignore files configure the tools; nested ones are rejected.',
    ],
    ['sources-visible-to-git', 'Linters skip Git-ignored files, so no source file may be ignored.'],
  ])
  for (const violation of violations) {
    console.error(`${violation.path}:${violation.line}  [${violation.rule}] ${violation.text}`)
  }
  console.error(`\n${violations.length} red-line violation(s):`)
  for (const id of new Set(violations.map((violation) => violation.rule))) {
    console.error(`  ${id}: ${descriptions.get(id) ?? ''}`)
  }
  process.exit(1)
}
// Line rules, syntax rules (one id may be shared by both), structural rules and the two file-level checks.
const ruleIds = new Set([
  ...RED_LINE_RULES.map((rule) => rule.id),
  ...AST_RED_LINE_RULES.map((rule) => rule.id),
  ...Object.keys(STRUCTURAL_DESCRIPTIONS),
  TEST_TAMPERING.id,
  'single-lint-config',
  'sources-visible-to-git',
])
const ruleCount = ruleIds.size
console.log(
  `Red-line check passed (${files.length} files, ${ruleCount} rules; comments of the ${SELF.size} rule files checked too).`,
)
