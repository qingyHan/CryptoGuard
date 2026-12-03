/**
 * The data pipeline as the monitoring overview describes it: Kafka takes the trades in, Flink derives
 * from them, ClickHouse stores the results. Each stage reports its own status; a stage the overview
 * leaves out, or describes in a way that cannot be read, is `unknown` rather than assumed healthy.
 */

/**
 * - ok: running.
 * - starting: not producing yet (just started, or no data observed).
 * - degraded: running but stale, disconnected, stopped or partly failing.
 * - failed: the stage reports an error.
 * - unknown: no readable status.
 */
export type StageHealth = 'ok' | 'starting' | 'degraded' | 'failed' | 'unknown'

/** The backend's stage statuses (DataFlowMonitorService) as a health. */
export function stageHealthOf(status: string | undefined): StageHealth {
  switch (status?.toUpperCase() ?? '') {
    case 'RUNNING':
    case 'HEALTHY':
      return 'ok'
    case 'STARTING':
      return 'starting'
    case 'DEGRADED':
    case 'DISCONNECTED':
    case 'STOPPED':
      return 'degraded'
    case 'ERROR':
    case 'FAILED':
      return 'failed'
    default:
      return 'unknown'
  }
}

export interface KafkaStage {
  health: StageHealth
  /** Rate of recorded producer acknowledgements for raw trades. */
  ratePerSecond: number | undefined
  /** Messages waiting for a consumer. */
  lag: number | undefined
  /** Time of the latest recorded raw-trade acknowledgement (epoch ms). */
  lastMessageAt: number | undefined
}

export interface FlinkStage {
  health: StageHealth
  /** Observed output rate for the one-minute K-line topic. */
  klineOutputRatePerSecond: number | undefined
  /** The jobs the platform needs, and which of them are running. */
  requiredJobs: readonly string[]
  runningRequiredJobs: readonly string[]
  failedJobs: number | undefined
  restartingJobs: number | undefined
  /** When the last checkpoint completed (epoch ms). */
  lastCheckpointAt: number | undefined
}

export interface ClickHouseStage {
  health: StageHealth
  writesPerSecond: number | undefined
  recordsWritten: number | undefined
  /** Tables observed for the recent insert rate and last insert time; empty means undeclared. */
  writeObservationTables: readonly string[]
  lastWriteAt: number | undefined
}

export interface PipelineOverview {
  /** When the backend made the overview (epoch ms). */
  at: number | undefined
  /** The backend's own verdict over all stages. */
  health: StageHealth
  kafka: KafkaStage | undefined
  flink: FlinkStage | undefined
  clickhouse: ClickHouseStage | undefined
}

/** Required Flink jobs that are not running, in the order the backend lists them. */
export const missingJobs = (flink: FlinkStage): string[] =>
  flink.requiredJobs.filter((job) => !flink.runningRequiredJobs.includes(job))
