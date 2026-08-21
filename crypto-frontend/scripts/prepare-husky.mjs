import { spawnSync } from 'node:child_process'
import { existsSync } from 'node:fs'
import { dirname, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const frontendRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const repositoryRoot = resolve(frontendRoot, '..')
const huskyBin = resolve(frontendRoot, 'node_modules', 'husky', 'bin.js')
const hooksDirectory = relative(repositoryRoot, resolve(frontendRoot, '.husky')).replaceAll('\\', '/')

if (existsSync(huskyBin) && existsSync(resolve(repositoryRoot, '.git'))) {
  const result = spawnSync(process.execPath, [huskyBin, hooksDirectory], {
    cwd: repositoryRoot,
    stdio: 'inherit'
  })

  if (result.error) {
    console.warn(`[prepare] Husky installation skipped: ${result.error.message}`)
  }
}
