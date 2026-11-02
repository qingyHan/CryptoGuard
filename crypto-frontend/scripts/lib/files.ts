import { readdirSync, readFileSync, statSync } from 'node:fs'
import { join, relative, sep } from 'node:path'

export const PROJECT_ROOT = join(import.meta.dirname, '..', '..')

const SKIPPED_DIRECTORIES = new Set([
  'node_modules',
  'dist',
  'coverage',
  'playwright-report',
  'test-results',
  'test-reports',
  'build-report',
])

/** Lists files under `directory` (relative to the project root), POSIX-style paths. */
export function listFiles(directory: string, extensions: readonly string[]): string[] {
  return listFilesWhere(directory, (name) => extensions.some((extension) => name.endsWith(extension)))
}

/** Lists files under `directory` whose file name satisfies `accept`, POSIX-style paths, sorted. */
export function listFilesWhere(directory: string, accept: (name: string) => boolean): string[] {
  const absolute = join(PROJECT_ROOT, directory)
  const result: string[] = []
  const walk = (current: string): void => {
    for (const entry of readdirSync(current)) {
      // Generated and installed directories exist only at the project root; a source folder that
      // happens to be called coverage/ or dist/ deeper down is scanned like any other.
      if (current === PROJECT_ROOT && SKIPPED_DIRECTORIES.has(entry)) continue
      if (entry === 'node_modules') continue
      const path = join(current, entry)
      if (statSync(path).isDirectory()) {
        walk(path)
      } else if (accept(entry)) {
        result.push(relative(PROJECT_ROOT, path).split(sep).join('/'))
      }
    }
  }
  try {
    walk(absolute)
  } catch (error: unknown) {
    if (error instanceof Error && 'code' in error && error.code === 'ENOENT') return []
    throw error
  }
  return result.toSorted()
}

export function readProjectFile(path: string): string {
  return readFileSync(join(PROJECT_ROOT, path), 'utf8')
}
