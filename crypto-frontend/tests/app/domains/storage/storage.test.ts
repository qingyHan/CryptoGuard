import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'

import {
  bytesText,
  exhaustionOf,
  isFinished,
  latestJobOf,
  policiesByStore,
  policyDraftOf,
  policyError,
  policyRisk,
  riskDescription,
  RISK_TEXT,
  type RetentionPolicy,
  type TrendPoint,
} from '@/domains/storage'
import {
  fetchJob,
  fetchOverview,
  fetchPolicies,
  fetchTrend,
  runJob,
  updatePolicy,
} from '@/domains/storage/api/storage-api'
import { jobAnswerFrom, jobFrom, runBody } from '@/domains/storage/model/job'
import { overviewFrom, riskFrom } from '@/domains/storage/model/overview'
import { policiesFrom, policyAnswerFrom, policyBody } from '@/domains/storage/model/policy'
import { trendFrom } from '@/domains/storage/model/trend'
import { ApiError, createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { sample, type SampleName } from '@test/fixtures/samples'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'

function client() {
  return createHttpClient({ session: createSession({ refresh: async () => null, channel: null, locks: null }) })
}

/** The `data` of a sample. */
function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  return body.data
}

const DAY = 86_400_000
const GB = 1024 ** 3

const point = (at: number, volume: number | undefined): TrendPoint => ({
  at,
  volume,
  mysql: undefined,
  clickhouse: undefined,
  kafka: undefined,
  lakehouse: undefined,
})

const policy = (fields: Partial<RetentionPolicy> = {}): RetentionPolicy => ({
  id: 5,
  layer: 'CLICKHOUSE_DWD_TRADE_NORM',
  store: 'ClickHouse',
  ttlDays: 60,
  enabled: true,
  compressCodec: 'zstd',
  archiveEnabled: true,
  activeWindow: '02:00-04:00',
  updatedBy: 0,
  updatedAt: undefined,
  ...fields,
})

describe('storage · overview and risk', () => {
  it('reads the captured overview: stores measured, Kafka and Lakehouse not, the volume healthy at 10%', () => {
    const overview = overviewFrom(dataOf('storage/overview.captured'))
    expect(overview).toMatchObject({
      mysqlBytes: 11_059_200,
      clickhouseBytes: 442_552_644,
      volumeBytes: 108_661_907_456,
      kafkaBytes: undefined,
      lakehouseBytes: undefined,
      policies: { total: 22, enabled: 22 },
      latestJob: undefined,
    })
    expect(overview.risk).toMatchObject({
      level: 'healthy',
      auditStatus: 'READY',
      usedBytes: 108_661_907_456,
      totalBytes: 1_081_101_176_832,
      usageRate: 0.1005,
      warnRate: 0.7,
      criticalRate: 0.85,
      warnBytes: undefined,
      criticalBytes: undefined,
    })
    expect(() => overviewFrom(null)).toThrow(TypeError)
    expect(() => overviewFrom([])).toThrow(TypeError)
  })

  it('an unreadable volume is unknown with no usage; its reason names the missing path [E-G7-26] [E-G7-28]', () => {
    const risk = riskFrom(
      {
        enabled: true,
        level: 'UNKNOWN',
        reason: 'data-volume-path-missing',
        auditReportStatus: 'UNAVAILABLE',
        dockerWslUsedBytes: 0,
        dockerWslTotalBytes: 0,
        dockerWslUsageRate: 0,
        warnRate: 0.7,
        criticalRate: 0.85,
      },
      5,
    )
    expect(risk).toMatchObject({
      level: 'unknown',
      auditStatus: 'UNAVAILABLE',
      usedBytes: undefined,
      totalBytes: undefined,
      usageRate: undefined,
    })
    expect(RISK_TEXT[risk.level]).toEqual({ title: '存储风险状态未知', label: '未知' })
    expect(riskDescription(risk)).toContain('数据卷路径不存在')
    expect(riskDescription({ ...risk, reason: 'data-volume-unreadable' })).toBe(
      '数据卷存在但无法读取容量信息，当前磁盘风险暂不可判定。',
    )
    expect(riskDescription({ ...risk, reason: 'other', auditStatus: 'UNKNOWN' })).toBe(
      '当前无法探测数据卷磁盘占用，状态为 UNKNOWN。',
    )
    // A level the backend does not name is unknown too; an absent audit status says so.
    expect(riskFrom({ level: 'SEVERE' }, undefined)).toMatchObject({ level: 'unknown', auditStatus: 'UNKNOWN' })
  })

  it('keeps measured zero and unknown fields in an incomplete audit reading', () => {
    const fields = {
      enabled: true,
      level: 'UNKNOWN',
      reason: 'data-volume-usage-incomplete',
      auditReportStatus: 'READY',
      volumeUsedBytes: 0,
      volumeTotalBytes: null,
    }
    const risk = riskFrom(fields, undefined)
    expect(risk).toMatchObject({
      level: 'unknown',
      auditStatus: 'READY',
      usedBytes: 0,
      totalBytes: undefined,
      usageRate: undefined,
    })
    expect(riskDescription(risk)).toBe('已采集部分数据卷读数，当前信息不足以判断存储风险。')
    expect(riskFrom({ ...fields, auditReportStatus: 'UNAVAILABLE' }, 5).usedBytes).toBeUndefined()
    expect(riskFrom({ ...fields, level: 'SEVERE' }, 5).usedBytes).toBeUndefined()
  })

  it('a critical volume keeps its usage and thresholds, held to 0–1; its words warn that the disk is not the project [E-G7-27]', () => {
    const risk = riskFrom(
      {
        enabled: true,
        level: 'critical',
        auditReportStatus: 'ready',
        volumeUsedBytes: 95,
        volumeTotalBytes: 100,
        volumeUsageRate: 0.95,
        warnRate: 0.7,
        criticalRate: 1.4,
        warnBytes: 0,
        criticalBytes: 90,
      },
      undefined,
    )
    expect(risk).toMatchObject({
      level: 'critical',
      auditStatus: 'READY',
      usedBytes: 95,
      totalBytes: 100,
      usageRate: 0.95,
      criticalRate: 1,
      warnBytes: undefined,
      criticalBytes: 90,
    })
    expect(RISK_TEXT.critical.label).toBe('高危')
    expect(riskDescription(risk)).toContain('整盘占用不等于本项目用量')
    expect(riskDescription({ ...risk, level: 'warn' })).toContain('接近告警阈值')
  })

  it('reads the older dockerWsl figures when the volume ones are missing, and the overview figure for usage last', () => {
    expect(riskFrom({ level: 'WARN', dockerWslUsedBytes: 7, dockerWslTotalBytes: 10 }, 3)).toMatchObject({
      level: 'warn',
      usedBytes: 7,
      totalBytes: 10,
    })
    expect(riskFrom({ level: 'HEALTHY' }, 3).usedBytes).toBe(3)
  })

  it('risk monitoring switched off is its own state, not healthy', () => {
    const risk = riskFrom({ enabled: false, level: 'HEALTHY', volumeUsageRate: 0.99 }, undefined)
    expect(risk.level).toBe('disabled')
    expect(RISK_TEXT.disabled).toEqual({ title: '风险监测已关闭', label: '未监测' })
    expect(riskDescription(risk)).toContain('告警已关闭')
    expect(RISK_TEXT.healthy).toEqual({ title: '存储风险处于健康区间', label: '正常' })
  })

  it('with monitoring off, an unreadable volume has no usage rather than the zeros the backend sends', () => {
    const risk = riskFrom(
      {
        enabled: false,
        level: 'HEALTHY',
        auditReportStatus: 'UNAVAILABLE',
        volumeUsedBytes: 0,
        volumeTotalBytes: 0,
        volumeUsageRate: 0,
      },
      undefined,
    )
    expect(risk).toMatchObject({ level: 'disabled', usedBytes: undefined, totalBytes: undefined, usageRate: undefined })
  })

  it('reads the latest run when there is one', () => {
    const data = dataOf('storage/overview.captured')
    const overview = overviewFrom({
      ...(typeof data === 'object' ? data : {}),
      latestJob: { jobId: 'LCJ-1', status: 'failed', errorSummary: 'boom' },
    })
    expect(overview.latestJob).toMatchObject({ jobId: 'LCJ-1', status: 'failed', errorSummary: 'boom' })
  })
})

describe('storage · trend', () => {
  it('reads the captured trend oldest first, every sample kept, the stores not measured left empty [E-G7-19→M76]', () => {
    const trend = trendFrom(dataOf('storage/trend.captured'))
    expect(trend.length).toBeGreaterThan(2)
    expect(trend.every((each, index) => index === 0 || (trend[index - 1]?.at ?? 0) <= each.at)).toBe(true)
    expect(trend.at(-1)).toMatchObject({
      at: Date.parse('2026-10-27T08:15:00Z'),
      mysql: 11_059_200,
      clickhouse: 442_445_550,
      volume: 108_712_140_800,
      kafka: undefined,
      lakehouse: undefined,
    })
  })

  it('sorts samples given out of order, leaves out one without a time and a negative figure', () => {
    const trend = trendFrom([
      { ts: '2026-10-27T08:10:00', dockerWslBytes: 2 },
      { ts: '2026-10-27T08:00:00', dockerWslBytes: -1 },
      { dockerWslBytes: 9 },
    ])
    expect(trend.map((each) => [each.at, each.volume])).toEqual([
      [Date.parse('2026-10-27T08:00:00Z'), undefined],
      [Date.parse('2026-10-27T08:10:00Z'), 2],
    ])
    expect(() => trendFrom({})).toThrow(TypeError)
    expect(() => trendFrom([1])).toThrow(TypeError)
  })

  it('estimates when the volume is full by a straight-line fit, from the fitted level at the last sample', () => {
    const start = Date.parse('2026-10-01T00:00:00Z')
    const points = [0, 1, 2, 3].map((day) => point(start + day * DAY, (50 + day * 10) * GB))
    const exhaustion = exhaustionOf(points, 100 * GB)
    expect(exhaustion.kind).toBe('estimate')
    const estimate = exhaustion.kind === 'estimate' ? exhaustion : { at: Number.NaN, bytesPerDay: Number.NaN }
    expect(estimate.bytesPerDay).toBeCloseTo(10 * GB, -3)
    expect(estimate.at).toBeCloseTo(start + 5 * DAY, -3)
  })

  it('makes no estimate from under a day of samples, a volume not growing, or without capacity', () => {
    const start = Date.parse('2026-10-01T00:00:00Z')
    expect(exhaustionOf([point(start, GB), point(start + DAY / 2, 2 * GB)], 10 * GB)).toEqual({ kind: 'too-short' })
    expect(exhaustionOf([point(start, 2 * GB), point(start + 2 * DAY, GB)], 10 * GB)).toMatchObject({
      kind: 'not-growing',
    })
    expect(exhaustionOf([point(start, GB), point(start, GB)], 10 * GB)).toEqual({ kind: 'too-short' })
    expect(exhaustionOf([point(start, GB), point(start + DAY, 2 * GB)], undefined)).toEqual({ kind: 'unknown' })
    expect(exhaustionOf([point(start, GB), point(start + DAY, undefined)], 10 * GB)).toEqual({ kind: 'unknown' })
    // Already past capacity: full now, not in the past.
    const over = exhaustionOf([point(start, 20 * GB), point(start + DAY, 30 * GB)], 10 * GB)
    expect(over).toMatchObject({ kind: 'estimate', at: start + DAY })
  })

  it('writes bytes in 1024 steps, unknown as 「未采集」 and nothing as 0 B [E-G7-22]', () => {
    expect(bytesText(undefined)).toBe('未采集')
    expect(bytesText(Number.NaN)).toBe('未采集')
    expect(bytesText(0)).toBe('0 B')
    expect(bytesText(-5)).toBe('0 B')
    expect(bytesText(1536)).toBe('1.50 KB')
    expect(bytesText(101 * GB)).toBe('101 GB')
    expect(bytesText(2 * 1024 ** 5)).toBe('2048 TB')
  })
})

describe('storage · policies', () => {
  it('reads the captured policies with their store from the layer prefix, enabled from 0/1', () => {
    const policies = policiesFrom(dataOf('storage/policies.captured'))
    expect(policies.length).toBe(22)
    expect(policies.find((each) => each.layer === 'CLICKHOUSE_DWD_TRADE_NORM')).toMatchObject({
      id: 5,
      store: 'ClickHouse',
      ttlDays: 60,
      enabled: true,
      compressCodec: 'zstd',
      archiveEnabled: true,
      activeWindow: '02:00-04:00',
      updatedAt: Date.parse('2026-10-16T15:08:56Z'),
    })
    const groups = policiesByStore(policies)
    expect(groups.map((group) => group.store)).toEqual(
      ['ClickHouse', 'Lakehouse', 'MySQL'].filter((store) => policies.some((each) => each.store === store)),
    )
    const names = groups[0]?.policies.map((each) => each.layer) ?? []
    expect(names).toEqual(names.toSorted((a, b) => a.localeCompare(b)))
  })

  it('leaves out a row without an id or layer, and puts an unknown prefix under 其他', () => {
    expect(
      policiesFrom([
        { id: 1, layer: 'MYSQL_ALERTS', enabled: 0, archiveEnabled: false },
        { id: 2, layer: 'LAKEHOUSE_RAW', enabled: true },
        { id: 3, layer: 'REDIS_CACHE', enabled: 2 },
        { layer: 'NO_ID' },
        { id: 4 },
      ]).map((each) => [each.store, each.enabled, each.archiveEnabled]),
    ).toEqual([
      ['MySQL', false, false],
      ['Lakehouse', true, undefined],
      ['其他', false, undefined],
    ])
    expect(() => policiesFrom({})).toThrow(TypeError)
    expect(policyAnswerFrom(dataOf('storage/policy-saved.ok'))).toMatchObject({ id: 5, ttlDays: 45, updatedBy: 7 })
    expect(() => policyAnswerFrom({ layer: 'X' })).toThrow(TypeError)
  })

  it('takes 1–3650 whole days, and sends the days as a number with the switch', () => {
    const draft = policyDraftOf(policy())
    expect(draft).toEqual({ ttlDays: '60', enabled: true })
    expect(policyDraftOf(policy({ ttlDays: undefined })).ttlDays).toBe('')
    expect(policyError(draft)).toBeUndefined()
    for (const days of ['0', '3651', '1.5', '', 'abc'])
      expect(policyError({ ...draft, ttlDays: days })).toBe('保留天数须为 1–3650 的整数')
    expect(policyError({ ...draft, ttlDays: '3650' })).toBeUndefined()
    expect(policyBody({ ttlDays: '45', enabled: false })).toEqual({ ttlDays: 45, enabled: false })
  })

  it('warns when saving would make the next clean-up delete more: shorter days, or switching it on', () => {
    expect(policyRisk(policy(), { ttlDays: '30', enabled: true })).toContain('从 60 天缩短到 30 天')
    expect(policyRisk(policy({ enabled: false }), { ttlDays: '60', enabled: true })).toContain('启用后')
    expect(policyRisk(policy(), { ttlDays: '90', enabled: true })).toBeUndefined()
    expect(policyRisk(policy(), { ttlDays: '30', enabled: false })).toBeUndefined()
    expect(policyRisk(policy({ ttlDays: undefined }), { ttlDays: '30', enabled: true })).toBeUndefined()
  })
})

describe('storage · runs', () => {
  it('uses refreshed outcomes and recovery rounds without reviving old reports', () => {
    const running = jobFrom({ jobId: 'same', status: 'RUNNING', attemptCount: 1, updatedAt: 1000 })
    const finished = jobFrom({ jobId: 'same', status: 'SUCCESS', attemptCount: 1, updatedAt: 2000 })
    const resumed = jobFrom({ jobId: 'same', status: 'RUNNING', attemptCount: 2, updatedAt: 1500 })
    expect(latestJobOf(undefined, finished)).toBe(finished)
    expect(latestJobOf(running, undefined)).toBe(running)
    expect(latestJobOf(running, finished)).toBe(finished)
    expect(latestJobOf(finished, running)).toBe(finished)
    expect(latestJobOf(finished, resumed)).toBe(resumed)
    expect(latestJobOf(resumed, finished)).toBe(resumed)
    const old = jobFrom({ jobId: 'same', status: 'RUNNING' })
    const oldFinished = jobFrom({ jobId: 'same', status: 'SUCCESS' })
    expect(latestJobOf(old, oldFinished)).toBe(oldFinished)
    expect(latestJobOf(oldFinished, old)).toBe(oldFinished)
    expect(latestJobOf(old, old)).toBe(old)
    const other = jobFrom({ jobId: 'other' })
    expect(latestJobOf(old, other)).toBe(old)
    const later = jobFrom({ jobId: 'other', startAt: 2000 })
    const earlier = jobFrom({ jobId: 'earlier', startAt: 1000 })
    expect(latestJobOf(old, later)).toBe(later)
    expect(latestJobOf(earlier, later)).toBe(later)
    expect(latestJobOf(later, earlier)).toBe(later)
  })

  it('reads a run, its status in any case; one without an id is not an answer', () => {
    expect(jobAnswerFrom(dataOf('storage/run.failed'))).toMatchObject({
      jobId: 'LCJ-20261101080100-e5f6a7b8',
      jobType: 'RETENTION_CYCLE',
      triggerMode: 'manual',
      status: 'failed',
      startAt: Date.parse('2026-11-01T07:59:58Z'),
      errorSummary: 'CLICKHOUSE_DWD_TRADE_NORM: DataAccessResourceFailureException',
    })
    expect(jobFrom({ status: 'Running' }).status).toBe('running')
    expect(jobFrom({ attemptCount: 2 }).attemptCount).toBe(2)
    expect(jobFrom({}).attemptCount).toBeUndefined()
    expect(jobFrom({ status: 'QUEUED' }).status).toBe('unknown')
    expect(() => jobAnswerFrom({ status: 'SUCCESS' })).toThrow(TypeError)
    expect(() => jobAnswerFrom('x')).toThrow(TypeError)
    expect(isFinished(jobFrom({ status: 'SUCCESS' }))).toBe(true)
    expect(isFinished(jobFrom({ status: 'FAILED' }))).toBe(true)
    expect(isFinished(jobFrom({ status: 'RUNNING' }))).toBe(false)
  })

  it('always asks for a fresh run, never the day’s earlier one', () => {
    expect(runBody(true)).toEqual({ jobType: 'RETENTION_CYCLE', force: true, dryRun: true })
    expect(runBody(false)).toEqual({ jobType: 'RETENTION_CYCLE', force: true, dryRun: false })
  })
})

describe('storage · api', () => {
  it('a refused or failed answer is an error that carries its status [E-G7-23]', async () => {
    const statuses = [401, 403, 500]
    const queue = [...statuses]
    server.use(
      http.get('/api/admin/storage/overview', () => {
        const status = queue.shift() ?? 500
        return HttpResponse.json({ code: status, message: 'no', success: false }, { status })
      }),
    )
    const failures = await Promise.all(
      statuses.map(() => fetchOverview(client(), new AbortController().signal).catch((error: unknown) => error)),
    )
    expect(failures.every((failure) => failure instanceof ApiError)).toBe(true)
    expect(
      failures
        .map((failure) => (failure instanceof ApiError ? failure.status : 0))
        .toSorted((a, b) => (a ?? 0) - (b ?? 0)),
    ).toEqual(statuses)
    server.use(http.get('/api/admin/storage/overview', () => respondWith('storage/overview.captured')))
    await expect(fetchOverview(client(), new AbortController().signal)).resolves.toMatchObject({
      mysqlBytes: 11_059_200,
    })
  })

  it('asks for the trend over the chosen days [E-G7-24]', async () => {
    const asked: string[] = []
    server.use(
      http.get('/api/admin/storage/usage/trend', ({ request }) => {
        asked.push(new URL(request.url).search)
        return respondWith('storage/trend.captured')
      }),
    )
    await fetchTrend(client(), 30, new AbortController().signal)
    expect(asked).toEqual(['?days=30'])
  })

  it('saves a policy with PUT to its own path, and runs and follows a clean-up [E-G7-25]', async () => {
    const writes: string[] = []
    server.use(
      http.put('/api/admin/lifecycle/policies/:policyId', async ({ request, params }) => {
        writes.push(`PUT ${String(params['policyId'])} ${await request.text()}`)
        return respondWith('storage/policy-saved.ok')
      }),
      http.post('/api/admin/lifecycle/jobs/run', async ({ request }) => {
        writes.push(`POST ${await request.text()}`)
        return respondWith('storage/preview.ok')
      }),
      http.get('/api/admin/lifecycle/jobs/:jobId', ({ params }) => {
        writes.push(`GET ${String(params['jobId'])}`)
        return respondWith('storage/run.ok')
      }),
      http.get('/api/admin/lifecycle/policies', () => respondWith('storage/policies.captured')),
    )
    await updatePolicy(client(), 5, { ttlDays: '45', enabled: true })
    await expect(runJob(client(), true)).resolves.toMatchObject({ jobType: 'RETENTION_PREVIEW', status: 'success' })
    await expect(fetchJob(client(), 'LCJ-1', new AbortController().signal)).resolves.toMatchObject({
      status: 'success',
    })
    await expect(fetchPolicies(client(), new AbortController().signal)).resolves.toHaveLength(22)
    expect(writes).toEqual([
      'PUT 5 {"ttlDays":45,"enabled":true}',
      'POST {"jobType":"RETENTION_CYCLE","force":true,"dryRun":true}',
      'GET LCJ-1',
    ])
  })
})
