/**
 * Readers for the monitoring responses. Each keeps only the fields the pages use. The overview is read
 * stage by stage: a stage that is missing or cannot be read becomes undefined (shown as unknown) without
 * failing the others. A body that is not an object at all fails the read.
 */
import { isRecord } from '@/shared/lib/fields'

import type { ClickHouseStage, FlinkStage, KafkaStage, PipelineOverview } from '../model/pipeline'
import { stageHealthOf } from '../model/pipeline'
import type { SourceConnection, SourcesHealth } from '../model/sources'
import { sourcesStatusOf } from '../model/sources'
import { booleanAt, countAt, instantAt, numberAt, recordOf, shareAt, stringAt, stringsAt } from './response-fields'

function kafkaOf(value: unknown): KafkaStage | undefined {
  if (!isRecord(value)) return undefined
  const health = stageHealthOf(stringAt(value, 'status'))
  const rate = numberAt(value, 'messagesPerSecond')
  const lagStatus = stringAt(value, 'consumerLagStatus')
  const lagObserved = lagStatus === 'OBSERVED' || (lagStatus === undefined && health !== 'failed')
  return {
    health,
    ratePerSecond: health !== 'failed' && rate !== undefined && rate >= 0 ? rate : undefined,
    lag: lagObserved ? (countAt(value, 'consumerLag') ?? countAt(value, 'lag')) : undefined,
    lastMessageAt: health === 'failed' ? undefined : instantAt(value, 'lastMessageTime'),
  }
}

function flinkOf(value: unknown): FlinkStage | undefined {
  if (!isRecord(value)) return undefined
  const rate =
    value['observationScope'] === 'FLINK_KLINE_1M_OUTPUT_OBSERVATIONS' ? numberAt(value, 'recordsPerSecond') : undefined
  return {
    health: stageHealthOf(stringAt(value, 'status')),
    klineOutputRatePerSecond: rate !== undefined && rate >= 0 ? rate : undefined,
    requiredJobs: stringsAt(value, 'requiredJobs'),
    runningRequiredJobs: stringsAt(value, 'runningRequiredJobs'),
    failedJobs: countAt(value, 'failedJobCount'),
    restartingJobs: countAt(value, 'restartingJobCount'),
    lastCheckpointAt: instantAt(value, 'lastCheckpointTime'),
  }
}

/**
 * The ClickHouse stage. Without any write time the backend sends none and calls the stage unknown; a
 * last write over two minutes old makes it degraded.
 */
function clickHouseOf(value: unknown): ClickHouseStage | undefined {
  if (!isRecord(value)) return undefined
  const scope = value['writeObservationTables']
  return {
    health: stageHealthOf(stringAt(value, 'status')),
    writesPerSecond: numberAt(value, 'writesPerSecond'),
    recordsWritten: countAt(value, 'recordsWritten'),
    writeObservationTables:
      Array.isArray(scope) && scope.every((item): item is string => typeof item === 'string' && item.trim() !== '')
        ? scope
        : [],
    lastWriteAt: instantAt(value, 'lastWriteTime'),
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
    clickhouse: clickHouseOf(body['clickhouse']),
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
