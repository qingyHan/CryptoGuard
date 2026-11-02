import { describe, expect, it } from 'vitest'
import { z } from 'zod'

import { listFiles, listFilesWhere, readProjectFile } from '../../../scripts/lib/files.ts'
import { readJson } from '../../../scripts/lib/json.ts'

describe('project file helpers', () => {
  it('lists files recursively with POSIX paths, filtered by extension and sorted', () => {
    const files = listFiles('scripts', ['.ts'])
    expect(files).toContain('scripts/lib/files.ts')
    expect(files).toContain('scripts/checks/palette.ts')
    expect(files).toEqual(files.toSorted())
    expect(files.every((file) => file.endsWith('.ts'))).toBe(true)
  })

  it('lists files by a name predicate, e.g. configuration files wherever they are', () => {
    expect(listFilesWhere('.', (name) => name === 'package.json')).toEqual(['package.json'])
  })

  it('never descends into generated or installed directories', () => {
    expect(listFiles('.', ['.js']).filter((file) => /^(node_modules|dist|coverage)\//.test(file))).toEqual([])
  })

  it('returns nothing for a directory that does not exist, but rethrows other errors', () => {
    expect(listFiles('no/such/directory', ['.ts'])).toEqual([])
    expect(() => listFiles('package.json', ['.ts'])).toThrow(/ENOTDIR/)
  })

  it('reads a project file relative to the project root', () => {
    expect(readProjectFile('package.json')).toContain('"name": "crypto-guard-frontend"')
  })

  it('validates JSON against a schema and names the file when the shape is wrong', () => {
    expect(readJson('package.json', z.object({ name: z.string() }))).toEqual({ name: 'crypto-guard-frontend' })
    expect(() => readJson('package.json', z.object({ name: z.number() }))).toThrow(
      /^package\.json does not have the expected shape:/,
    )
  })
})
