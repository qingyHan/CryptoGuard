import { z } from 'zod'

import { endpointKey, endpointRefSchema, type EndpointRef, type LocatedEndpoint } from './endpoint-scan.ts'

export const additionalEndpointSchema = endpointRefSchema.extend({ reason: z.string().min(1) })
export type AdditionalEndpoint = z.infer<typeof additionalEndpointSchema>

export interface CoverageReport {
  covered: number
  total: number
  missing: EndpointRef[]
  /** Declared endpoints that the baseline never called and that are not registered as additions. */
  undeclaredAdditions: LocatedEndpoint[]
  /** The same endpoint declared in more than one place. */
  duplicates: LocatedEndpoint[]
}

export function computeCoverage(
  baseline: readonly EndpointRef[],
  declared: readonly LocatedEndpoint[],
  additions: readonly AdditionalEndpoint[],
): CoverageReport {
  const declaredKeys = new Set<string>()
  const duplicates: LocatedEndpoint[] = []
  for (const endpoint of declared) {
    const key = endpointKey(endpoint)
    if (declaredKeys.has(key)) duplicates.push(endpoint)
    declaredKeys.add(key)
  }
  const baselineKeys = new Set(baseline.map(endpointKey))
  const additionKeys = new Set(additions.map(endpointKey))
  const missing = baseline.filter((endpoint) => !declaredKeys.has(endpointKey(endpoint)))
  const undeclaredAdditions = declared.filter(
    (endpoint) => !baselineKeys.has(endpointKey(endpoint)) && !additionKeys.has(endpointKey(endpoint)),
  )
  return { covered: baseline.length - missing.length, total: baseline.length, missing, undeclaredAdditions, duplicates }
}
