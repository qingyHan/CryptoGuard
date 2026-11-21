/**
 * A retention clean-up run (`lifecycle_job_runs`). The backend runs every enabled policy in turn; a
 * dry run (`RETENTION_PREVIEW`) counts without deleting and reports nothing of what it counted. Only
 * the Lakehouse files it deletes are measured (`reclaimedBytes`): MySQL and ClickHouse deletions are
 * not, and ClickHouse reclaims space later on its own.
 */
import { countIn, isRecord, momentIn, textIn, type Fields } from '@/shared/lib/fields'

export type JobStatus = 'success' | 'failed' | 'running' | 'unknown'

export interface LifecycleJob {
  jobId: string | undefined
  /** RETENTION_CYCLE, or RETENTION_PREVIEW for a dry run. */
  jobType: string | undefined
  /** manual or scheduled. */
  triggerMode: string | undefined
  status: JobStatus
  startAt: number | undefined
  endAt: number | undefined
  bytesBefore: number | undefined
  bytesAfter: number | undefined
  /** Lakehouse files deleted; MySQL and ClickHouse are not counted. */
  reclaimedBytes: number | undefined
  errorSummary: string | undefined
  /** Includes restarted executions; older servers may not report it. */
  attemptCount?: number | undefined
  updatedAt?: number | undefined
}

const STATUSES: Readonly<Record<string, JobStatus>> = { SUCCESS: 'success', FAILED: 'failed', RUNNING: 'running' }

export function jobFrom(fields: Fields): LifecycleJob {
  return {
    jobId: textIn(fields, 'jobId'),
    jobType: textIn(fields, 'jobType'),
    triggerMode: textIn(fields, 'triggerMode'),
    status: STATUSES[textIn(fields, 'status')?.toUpperCase() ?? ''] ?? 'unknown',
    startAt: momentIn(fields, 'startAt'),
    endAt: momentIn(fields, 'endAt'),
    bytesBefore: countIn(fields, 'bytesBefore'),
    bytesAfter: countIn(fields, 'bytesAfter'),
    reclaimedBytes: countIn(fields, 'reclaimedBytes'),
    errorSummary: textIn(fields, 'errorSummary'),
    attemptCount: countIn(fields, 'attemptCount'),
    updatedAt: momentIn(fields, 'updatedAt'),
  }
}

/** `POST /admin/lifecycle/jobs/run` and `GET /admin/lifecycle/jobs/{jobId}`: a run with its id. */
export function jobAnswerFrom(data: unknown): LifecycleJob {
  if (!isRecord(data)) throw new TypeError('The lifecycle job is not an object.')
  const job = jobFrom(data)
  if (job.jobId === undefined) throw new TypeError('The lifecycle job has no id.')
  return job
}

/** A run is over once it succeeded or failed. */
export const isFinished = (job: LifecycleJob): boolean => job.status === 'success' || job.status === 'failed'

/** A refreshed overview can finish, or restart, the same run after this page stopped following it. */
export function latestJobOf(
  started: LifecycleJob | undefined,
  listed: LifecycleJob | undefined,
): LifecycleJob | undefined {
  if (started === undefined) return listed
  if (listed === undefined) return started
  if (listed.jobId === started.jobId) {
    if (
      listed.attemptCount !== undefined &&
      started.attemptCount !== undefined &&
      listed.attemptCount !== started.attemptCount
    )
      return listed.attemptCount > started.attemptCount ? listed : started
    if (listed.updatedAt !== undefined && started.updatedAt !== undefined && listed.updatedAt !== started.updatedAt)
      return listed.updatedAt > started.updatedAt ? listed : started
    return isFinished(listed) && !isFinished(started) ? listed : started
  }
  if (listed.startAt === undefined) return started
  if (started.startAt === undefined) return listed
  return listed.startAt > started.startAt ? listed : started
}

export const JOB_STATUS_TEXT: Readonly<Record<JobStatus, string>> = {
  success: '成功',
  failed: '失败',
  running: '进行中',
  unknown: '状态未知',
}

export const JOB_TYPE_TEXT: Readonly<Record<string, string>> = {
  RETENTION_CYCLE: '保留期清理',
  RETENTION_PREVIEW: '清理演练',
}

/** The body of a clean-up: always a fresh run (`force`), never the day's earlier one reused. */
export const runBody = (dryRun: boolean): Readonly<Record<string, unknown>> => ({
  jobType: 'RETENTION_CYCLE',
  force: true,
  dryRun,
})

/** How often a run still under way is asked about, and for how long before the page stops asking. */
export const JOB_POLL_MS = 3_000
export const JOB_POLL_LIMIT_MS = 10 * 60_000
