/**
 * Readers for the monitoring responses. Each keeps only the fields the pages use. The overview is read
 * stage by stage: a stage that is missing or cannot be read becomes undefined (shown as unknown) without
 * failing the others. A body that is not an object at all fails the read.
 */
import type { ClickHouseStage, FlinkStage, KafkaStage, PipelineOverview } from '../model/pipeline'
import { stageHealthOf } from '../model/pipeline'
import type { QualityIncident, QualitySnapshot, Remediation, TrendPoint } from '../model/quality'
import { incidentStateOf, lifecycleOf } from '../model/quality'
import type { SourceConnection, SourcesHealth } from '../model/sources'
import { sourcesStatusOf } from '../model/sources'

type Fields = Readonly<Record<string, unknown>>

const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

function recordOf(value: unknown, what: string): Fields {
  if (!isRecord(value)) throw new TypeError(`The ${what} response is not an object.`)
  return value
}

const numberAt = (record: Fields, key: string): number | undefined => {
  const value = record[key]
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined
}

/** A count: a non-negative whole number. */
const countAt = (record: Fields, key: string): number | undefined => {
  const value = numberAt(record, key)
  return value !== undefined && Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

/** A share, 0–1. */
const shareAt = (record: Fields, key: string): number | undefined => {
  const value = numberAt(record, key)
  return value !== undefined && value >= 0 && value <= 1 ? value : undefined
}

/** An instant in epoch ms. */
const instantAt = (record: Fields, key: string): number | undefined => {
  const value = numberAt(record, key)
  return value !== undefined && value > 0 ? value : undefined
}

const stringAt = (record: Fields, key: string): string | undefined => {
  const value = record[key]
  return typeof value === 'string' ? value : undefined
}

const booleanAt = (record: Fields, key: string): boolean | undefined => {
  const value = record[key]
  return typeof value === 'boolean' ? value : undefined
}

const stringsAt = (record: Fields, key: string): string[] => {
  const value = record[key]
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string') : []
}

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

function kafkaOf(value: unknown): KafkaStage | undefined {
  if (!isRecord(value)) return undefined
  return {
    health: stageHealthOf(stringAt(value, 'status')),
    ratePerSecond: numberAt(value, 'messagesPerSecond'),
    lag: countAt(value, 'consumerLag') ?? countAt(value, 'lag'),
    lastMessageAt: instantAt(value, 'lastMessageTime'),
  }
}

function flinkOf(value: unknown): FlinkStage | undefined {
  if (!isRecord(value)) return undefined
  return {
    health: stageHealthOf(stringAt(value, 'status')),
    ratePerSecond: numberAt(value, 'recordsPerSecond'),
    requiredJobs: stringsAt(value, 'requiredJobs'),
    runningRequiredJobs: stringsAt(value, 'runningRequiredJobs'),
    failedJobs: countAt(value, 'failedJobCount'),
    restartingJobs: countAt(value, 'restartingJobCount'),
    lastCheckpointAt: instantAt(value, 'lastCheckpointTime'),
  }
}

/** The backend calls ClickHouse healthy exactly when its last write is under this old. */
const CLICKHOUSE_FRESH_MS = 120_000

/**
 * The ClickHouse stage. With no write time at all the backend sends the moment it computed the stage
 * instead, and calls the stage not running; a real write that recent would have made it running. So a
 * stage that is not running with a write under two minutes before the overview has no known write.
 */
function clickHouseOf(value: unknown, at: number | undefined): ClickHouseStage | undefined {
  if (!isRecord(value)) return undefined
  const health = stageHealthOf(stringAt(value, 'status'))
  const written = instantAt(value, 'lastWriteTime')
  const filledIn = health !== 'ok' && written !== undefined && at !== undefined && at - written < CLICKHOUSE_FRESH_MS
  return {
    health,
    writesPerSecond: numberAt(value, 'writesPerSecond'),
    recordsWritten: countAt(value, 'recordsWritten'),
    lastWriteAt: filledIn ? undefined : written,
  }
}

/** GET /monitor/overview (bare). */
export function pipelineOverviewOf(data: unknown): PipelineOverview {
  const body = recordOf(data, 'pipeline overview')
  const at = instantAt(body, 'timestamp')
  return {
    at,
    health: stageHealthOf(stringAt(body, 'status')),
    kafka: kafkaOf(body['kafka']),
    flink: flinkOf(body['flink']),
    clickhouse: clickHouseOf(body['clickhouse'], at),
  }
}

/** GET /monitor/sources. */
export function sourcesHealthOf(data: unknown): SourcesHealth {
  const body = recordOf(data, 'source health')
  const connectivity = body['selectedSourceConnectivity']
  const connections: SourceConnection[] = isRecord(connectivity)
    ? Object.entries(connectivity).flatMap(([name, value]) =>
        isRecord(value)
          ? [
              {
                name,
                connected: booleanAt(value, 'connected'),
                stale: booleanAt(value, 'stale'),
                lastSeenAgeMs: countAt(value, 'lastSeenAgeMs'),
                activeSymbols: countAt(value, 'activeSymbols'),
              },
            ]
          : [],
      )
    : []
  return {
    status: sourcesStatusOf(stringAt(body, 'status'), booleanAt(body, 'available')),
    coverage: shareAt(body, 'globalCoverage'),
    minHealthyCoverage: shareAt(body, 'minHealthyCoverage'),
    healthySymbols: countAt(body, 'healthySymbols'),
    degradedSymbols: countAt(body, 'degradedSymbols'),
    activeSymbols: countAt(body, 'activeSymbols'),
    connections: connections.toSorted((a, b) => a.name.localeCompare(b.name)),
    at: instantAt(body, 'updatedAt'),
  }
}

/**
 * GET /monitor/dq. Coverage, when missing, is what the backend derives it from: 1 − missing rate.
 *
 * With no scores in Redis (the collector stopped for two minutes) the backend sends an average of 0 and,
 * from the absent rates, 0 missing and 0 outliers, hence full coverage: nothing was measured. A score of
 * 0 is read as unknown, and with it rates of exactly 0, so the page does not show a perfect run.
 */
export function qualitySnapshotOf(data: unknown): QualitySnapshot {
  const body = recordOf(data, 'data quality')
  const score = shareAt(body, 'avgScore')
  const missingRate = shareAt(body, 'missingRate')
  const outlierRate = shareAt(body, 'outlierRate')
  const unmeasured = (score === undefined || score === 0) && missingRate === 0 && outlierRate === 0
  if (unmeasured)
    return {
      avgScore: undefined,
      missingRate: undefined,
      outlierRate: undefined,
      coverage: undefined,
      at: instantAt(body, 'timestamp'),
    }
  return {
    avgScore: score === 0 ? undefined : score,
    missingRate,
    outlierRate,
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
        // A minute without scores is written with an average of 0: a gap, not a measured zero.
        const unmeasured = field === 'avg_score' && value === 0
        return at === undefined || value === undefined || unmeasured ? [] : [{ at, value }]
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
  return {
    active: booleanAt(body, 'active'),
    action: stringAt(body, 'action'),
    reason: stringAt(body, 'reason'),
    expireAt: instantAt(body, 'expireAt'),
    impactedSymbols: stringsAt(body, 'impactedSymbols'),
  }
}
