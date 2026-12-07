import { remediationFrom } from '@/domains/dq/model'
import { isRecord } from '@/shared/lib/fields'

import type { QualityIncident, QualitySnapshot, Remediation, TrendPoint } from '../model/quality'
import { incidentStateOf, lifecycleOf } from '../model/quality'
import { booleanAt, countAt, instantAt, recordOf, shareAt, stringAt, stringsAt } from './response-fields'

/**
 * A time as the trend endpoints send it: ISO without a zone, which the backend means as UTC. A string
 * that carries its own zone keeps it.
 */
function utcInstantOf(value: unknown): number | undefined {
  if (typeof value !== 'string' || value === '') return undefined
  const zoned = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(value) ? value : `${value}Z`
  const parsed = Date.parse(zoned)
  return Number.isNaN(parsed) ? undefined : parsed
}

/**
 * GET /monitor/dq. With no scores in Redis (the collector stopped for two minutes) the backend sends
 * no average and `measured: false`; a rate it has no reading for is absent, and so is the coverage
 * derived from it (1 − missing rate).
 */
export function qualitySnapshotOf(data: unknown): QualitySnapshot {
  const body = recordOf(data, 'data quality')
  const missingRate = shareAt(body, 'missingRate')
  return {
    avgScore: shareAt(body, 'avgScore'),
    missingRate,
    outlierRate: shareAt(body, 'outlierRate'),
    coverage: shareAt(body, 'coverage') ?? (missingRate === undefined ? undefined : 1 - missingRate),
    at: instantAt(body, 'timestamp'),
  }
}

/**
 * GET /monitor/dq/trend or /monitor/sources/trend: rows newest first, read into points oldest first.
 * Rows without a readable time or value are left out; an empty list is an empty trend.
 */
export function trendOf(field: 'avg_score' | 'global_coverage'): (data: unknown) => TrendPoint[] {
  return (data) => {
    if (!Array.isArray(data)) throw new TypeError('The trend response is not a list.')
    return data
      .flatMap((row: unknown) => {
        if (!isRecord(row)) return []
        const at = utcInstantOf(row['ts'])
        const value = shareAt(row, field)
        // A minute without scores has no row: it shows as a gap.
        return at === undefined || value === undefined ? [] : [{ at, value }]
      })
      .toSorted((a, b) => a.at - b.at)
  }
}

/** GET /monitor/dq/incident. */
export function qualityIncidentOf(data: unknown): QualityIncident {
  const body = recordOf(data, 'quality incident')
  const reason = stringAt(body, 'statusReason')
  const reasons = stringsAt(body, 'reasons')
  return {
    state: incidentStateOf(stringAt(body, 'status')),
    severity: stringAt(body, 'severity'),
    lifecycle: lifecycleOf(stringAt(body, 'lifecycleStatus')),
    operatorActionRequired: booleanAt(body, 'operatorActionRequired'),
    reasons: reasons.length > 0 ? reasons : reason === undefined ? [] : [reason],
    quarantined: countAt(body, 'recentQuarantinedEvents'),
    at: instantAt(body, 'updatedAt'),
  }
}

/** GET /monitor/dq/remediation. */
export function remediationOf(data: unknown): Remediation {
  const body = recordOf(data, 'remediation')
  const impacted = body['impactedSymbols']
  if (impacted !== undefined && (!Array.isArray(impacted) || !impacted.every(isRecord)))
    throw new TypeError('The DQ impacted symbols response is not a list of observations.')
  const impactedSymbols = (Array.isArray(impacted) ? impacted : []).map((value: unknown) => {
    const row = recordOf(value, 'DQ impacted symbol')
    const symbol = stringAt(row, 'std_symbol')
    if (symbol === undefined) throw new TypeError('The DQ impacted symbol has no identity.')
    return { symbol, rejectedCount: countAt(row, 'rejected_count') }
  })
  return {
    ...remediationFrom(body),
    impactedSymbols,
  }
}
