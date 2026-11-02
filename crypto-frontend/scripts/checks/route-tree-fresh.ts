/**
 * The router plugin regenerates src/app/route-tree.gen.ts during build and test. Run after
 * `npm run build`: fails when the regenerated file differs from the version Git knows (staged or
 * committed), i.e. when a route was added, renamed or removed without the updated tree.
 *
 * Git is the reference, so the check refuses to answer instead of passing when it cannot compare:
 * outside a Git checkout, or while the file is neither staged nor committed (stage it first).
 */
import { execFileSync } from 'node:child_process'

import { PROJECT_ROOT } from '../lib/files.ts'

const FILE = 'src/app/route-tree.gen.ts'

function git(args: string[]): boolean {
  try {
    execFileSync('git', args, { cwd: PROJECT_ROOT, stdio: 'ignore' })
    return true
  } catch {
    return false
  }
}

if (!git(['rev-parse', '--is-inside-work-tree'])) {
  console.error(`${FILE}: cannot check freshness outside a Git checkout.`)
  process.exit(1)
}
if (!git(['ls-files', '--error-unmatch', '--', FILE])) {
  console.error(`${FILE} is not tracked by Git; stage or commit it so its freshness can be checked.`)
  process.exit(1)
}
if (!git(['diff', '--quiet', '--', FILE])) {
  execFileSync('git', ['diff', '--', FILE], { cwd: PROJECT_ROOT, stdio: 'inherit' })
  console.error(
    `\n${FILE} changed when it was regenerated. Commit the regenerated file together with the route change.`,
  )
  process.exit(1)
}
console.log(`${FILE} is up to date.`)
