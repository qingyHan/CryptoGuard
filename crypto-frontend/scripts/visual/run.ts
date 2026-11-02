/**
 * Runs the visual tests (playwright.visual.config.ts) inside the official Playwright image of the
 * installed version, so every machine renders the same pixels. The site must be built first (the
 * npm script does so). `--update-snapshots` writes new baselines, to be reviewed before committing.
 */
import { spawnSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import { PROJECT_ROOT } from '../lib/files.ts'

const manifest: unknown = JSON.parse(
  readFileSync(join(PROJECT_ROOT, 'node_modules/@playwright/test/package.json'), 'utf8'),
)
const version =
  typeof manifest === 'object' && manifest !== null && 'version' in manifest && typeof manifest.version === 'string'
    ? manifest.version
    : undefined
if (version === undefined) throw new Error('@playwright/test is not installed.')

const image = `mcr.microsoft.com/playwright:v${version}-noble`
const update = process.argv.includes('--update-snapshots')
const result = spawnSync(
  'docker',
  [
    'run',
    '--rm',
    '--ipc=host',
    '--network=none',
    '-v',
    `${PROJECT_ROOT}:/work`,
    '-w',
    '/work',
    image,
    'npx',
    '--no-install',
    'playwright',
    'test',
    '-c',
    'playwright.visual.config.ts',
    ...(update ? ['--update-snapshots'] : []),
  ],
  // Git Bash rewrites /work into a Windows path unless told not to.
  { stdio: 'inherit', env: { ...process.env, MSYS_NO_PATHCONV: '1' } },
)
process.exit(result.status ?? 1)
