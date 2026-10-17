import type { z } from 'zod'

import { readProjectFile } from './files.ts'

/** Reads a project JSON file and validates it, so scripts never trust an unchecked shape. */
export function readJson<Schema extends z.ZodType>(path: string, schema: Schema): z.infer<Schema> {
  const result = schema.safeParse(JSON.parse(readProjectFile(path)))
  if (!result.success) {
    throw new Error(`${path} does not have the expected shape:\n${result.error.message}`)
  }
  return result.data
}
