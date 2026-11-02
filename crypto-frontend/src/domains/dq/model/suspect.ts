/**
 * Cross-source suspects (`GET /monitor/dq/suspect`): prices one exchange reported far from the consensus
 * of the others, found by the CrossSourceValidator job. Over an empty window the backend writes
 * `avg_deviation_sigma: "NaN"` and `latest_event_at: "1970-01-01T00:00:00"`; both are unknown here.
 */
import { countIn, isRecord, momentIn, numberIn, recordAt, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

/** What the page asks for: the last day, deviations of 3σ and more (the backend's own default). */
export const SUSPECT_HOURS = 24
export const SUSPECT_MIN_SIGMA = 3
const SUSPECT_LIMIT = 120

export interface SuspectQuery {
  symbol: string | undefined
  source: string | undefined
}

interface SuspectSource {
  source: string
  count: number | undefined
  maxSigma: number | undefined
}

interface SuspectRow {
  key: string
  symbol: string | undefined
  source: string | undefined
  sourceMedian: number | undefined
  consensusMedian: number | undefined
  sigma: number | undefined
  at: number | undefined
}

export interface SuspectSnapshot {
  total: number | undefined
  maxSigma: number | undefined
  sources: readonly SuspectSource[]
  rows: readonly SuspectRow[]
}

/** The 1970 the backend writes for "never" is not a time. */
const realMoment = (fields: Fields, name: string): number | undefined => {
  const at = momentIn(fields, name)
  return at === undefined || at <= 86_400_000 ? undefined : at
}

const isEntryList = (value: unknown): boolean => Array.isArray(value) && value.every(isRecord)

/** `GET /monitor/dq/suspect`: a summary object and two lists of objects, or the answer is broken. */
export function suspectFrom(data: unknown): SuspectSnapshot {
  if (!isRecord(data) || !isRecord(data['summary']) || !isEntryList(data['bySource']) || !isEntryList(data['items'])) {
    throw new TypeError('The DQ suspect response is not a summary with bySource and items.')
  }
  const summary = recordAt(data, 'summary')
  const total = countIn(summary, 'total_events')
  return {
    total,
    maxSigma: total === 0 ? undefined : numberIn(summary, 'max_deviation_sigma'),
    sources: recordsIn(data, 'bySource').flatMap((row) => {
      const source = textIn(row, 'suspect_source')
      return source === undefined
        ? []
        : [{ source, count: countIn(row, 'event_count'), maxSigma: numberIn(row, 'max_deviation_sigma') }]
    }),
    rows: recordsIn(data, 'items').map((row, index) => ({
      key: textIn(row, 'event_id') ?? `${textIn(row, 'symbol') ?? ''}:${textIn(row, 'source') ?? ''}:${String(index)}`,
      symbol: textIn(row, 'symbol'),
      source: textIn(row, 'source'),
      sourceMedian: numberIn(row, 'source_median'),
      consensusMedian: numberIn(row, 'consensus_median'),
      sigma: numberIn(row, 'deviation_sigma'),
      at: realMoment(row, 'event_time'),
    })),
  }
}

export function suspectParams(query: SuspectQuery): Readonly<Record<string, string>> {
  const params: Record<string, string> = {
    recentHours: String(SUSPECT_HOURS),
    limit: String(SUSPECT_LIMIT),
    minSigma: String(SUSPECT_MIN_SIGMA),
  }
  if (query.symbol !== undefined) params['symbol'] = query.symbol
  if (query.source !== undefined) params['source'] = query.source
  return params
}

/** How far a deviation is: 5σ and more stands out, 3σ and more is notable. */
export const sigmaTone = (sigma: number | undefined): 'high' | 'notable' | 'plain' =>
  sigma === undefined ? 'plain' : sigma >= 5 ? 'high' : sigma >= 3 ? 'notable' : 'plain'
