/**
 * Installs the Git hooks from crypto-frontend/.husky. The repository root is one level up,
 * so Husky is pointed at this sub-directory. Skipped outside a Git checkout (e.g. Docker builds).
 */
import { execFileSync } from 'node:child_process'
import { existsSync } from 'node:fs'
import { join } from 'node:path'

import { PROJECT_ROOT } from './lib/files.ts'

const repositoryRoot = join(PROJECT_ROOT, '..')
if (!existsSync(join(repositoryRoot, '.git'))) {
  console.log('prepare: not a Git checkout, skipping hook installation.')
} else {
  // Run Husky's entry script with the current Node binary: on Windows node_modules/.bin/husky is a
  // shell shim that execFileSync cannot spawn directly.
  execFileSync(process.execPath, [join(PROJECT_ROOT, 'node_modules', 'husky', 'bin.js'), 'crypto-frontend/.husky'], {
    cwd: repositoryRoot,
    stdio: 'inherit',
  })
}
