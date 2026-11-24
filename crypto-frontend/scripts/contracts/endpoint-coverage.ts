import { z } from 'zod'

import { endpointKey, endpointRefSchema, type EndpointRef, type LocatedEndpoint } from './endpoint-scan.ts'

export const additionalEndpointSchema = endpointRefSchema.extend({ reason: z.string().min(1) })
export type AdditionalEndpoint = z.infer<typeof additionalEndpointSchema>

/** A baseline endpoint the rebuild deliberately does not call: why, and the decision that says so (09 Mnn). */
export const retiredEndpointSchema = endpointRefSchema.extend({
  reason: z.string().min(1),
  decision: z.string().regex(/^M\d+$/),
})
export type RetiredEndpoint = z.infer<typeof retiredEndpointSchema>

/** Declared endpoints the backend's controllers do not have (FR-32): a call to one could only fail. */
export function missingFromBackend(
  declared: readonly LocatedEndpoint[],
  backend: readonly EndpointRef[],
): LocatedEndpoint[] {
  const known = new Set(backend.map(endpointKey))
  return declared.filter((endpoint) => !known.has(endpointKey(endpoint)))
}

export interface CoverageReport {
  covered: number
  /** Baseline endpoints retired on purpose, with a reason; they count as settled. */
  retired: number
  total: number
  /** Baseline endpoints neither declared nor retired. */
  missing: EndpointRef[]
  /** Retired endpoints that are declared after all, or that the baseline never called. */
  misretired: RetiredEndpoint[]
  /** Declared endpoints that the baseline never called and that are not registered as additions. */
  undeclaredAdditions: LocatedEndpoint[]
  /** The same endpoint declared in more than one place. */
  duplicates: LocatedEndpoint[]
}

export function computeCoverage(
  baseline: readonly EndpointRef[],
  declared: readonly LocatedEndpoint[],
  additions: readonly AdditionalEndpoint[],
  retirements: readonly RetiredEndpoint[] = [],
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
  const retiredKeys = new Set(retirements.map(endpointKey))
  const missing = baseline.filter(
    (endpoint) => !declaredKeys.has(endpointKey(endpoint)) && !retiredKeys.has(endpointKey(endpoint)),
  )
  const misretired = retirements.filter(
    (endpoint) => declaredKeys.has(endpointKey(endpoint)) || !baselineKeys.has(endpointKey(endpoint)),
  )
  const covered = baseline.filter((endpoint) => declaredKeys.has(endpointKey(endpoint))).length
  const undeclaredAdditions = declared.filter(
    (endpoint) => !baselineKeys.has(endpointKey(endpoint)) && !additionKeys.has(endpointKey(endpoint)),
  )
  return {
    covered,
    retired: baseline.length - covered - missing.length,
    total: baseline.length,
    missing,
    misretired,
    undeclaredAdditions,
    duplicates,
  }
}
