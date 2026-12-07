import { describe, expect, it } from 'vitest'

import type { AlertBacklog } from '@/domains/alerts'
import type { PipelineOverview, QualityIncident, SourcesHealth } from '@/domains/monitor'
import { verdictOf, type VerdictInput } from '@/pages/dashboard/verdict'

/** A pipeline whose Flink stage is `flink` and whose other stages run. */
const pipeline = (flink: PipelineOverview['health']): PipelineOverview => ({
  at: 1,
  health: flink,
  kafka: { health: 'ok', ratePerSecond: 228.8, lag: 0, lastMessageAt: 1 },
  flink: {
    health: flink,
    klineOutputRatePerSecond: undefined,
    requiredJobs: ['Trade Ingest Job'],
    runningRequiredJobs: ['Trade Ingest Job'],
    failedJobs: 0,
    restartingJobs: 0,
    lastCheckpointAt: 1,
  },
  clickhouse: { health: 'ok', writesPerSecond: 50, recordsWritten: 1000, lastWriteAt: 1, writeObservationTables: [] },
})

const incident = (state: QualityIncident['state']): QualityIncident => ({
  state,
  severity: undefined,
  lifecycle: 'open',
  operatorActionRequired: false,
  reasons: [],
  quarantined: 0,
  at: 1,
})

const sources = (status: SourcesHealth['status'], degraded = 0): SourcesHealth => ({
  status,
  coverage: 1,
  minHealthyCoverage: 0.666,
  healthySymbols: 4,
  degradedSymbols: degraded,
  activeSymbols: 4,
  connections: ['binance', 'bybit', 'okx'].map((name) => ({
    name,
    connected: true,
    stale: false,
    lastSeenAgeMs: 100,
    activeSymbols: 4,
  })),
  at: 1,
})

const backlog = (open: number, critical = 0, high = 0): AlertBacklog => ({
  open,
  critical,
  high,
  total: open,
})

const allFine: VerdictInput = {
  pipeline: pipeline('ok'),
  incident: incident('pass'),
  quality: { avgScore: 0.975, missingRate: 0, outlierRate: 0, coverage: 1, at: 1 },
  sources: sources('healthy'),
  backlog: backlog(0),
}

describe('verdictOf [B-D7-01]', () => {
  it('calls everything fine only when all four criteria are fine', () => {
    const verdict = verdictOf(allFine)
    expect(verdict).toMatchObject({ tone: 'ok', headline: '一切正常', detail: '' })
    expect(verdict.criteria.map((criterion) => [criterion.label, criterion.state, criterion.figure])).toEqual([
      ['数据链路', '链路通畅', '229 条/秒'],
      ['数据质量', '质量稳定', '质量分 97.5%'],
      ['行情源', '覆盖充足', '3 / 3 个交易所在线'],
      ['待处理预警', '没有待处理', '严重 0，高 0'],
    ])
  })

  it('counts what needs attention and names each, once, in one sentence', () => {
    const verdict = verdictOf({
      ...allFine,
      incident: incident('watch'),
      sources: sources('degraded', 9),
      backlog: backlog(10, 0, 2),
    })
    expect(verdict.tone).toBe('warning')
    expect(verdict.headline).toBe('有 3 项需要关注')
    expect(verdict.detail).toBe('数据质量观察中，9 个交易对覆盖不足，10 条预警待处理')
  })

  it('retains an aggregate backend failure even when the three displayed pipeline stages are healthy', () => {
    const verdict = verdictOf({ ...allFine, pipeline: { ...pipeline('ok'), health: 'failed' } })
    expect(verdict.tone).toBe('critical')
    expect(verdict.criteria.find((criterion) => criterion.id === 'pipeline')).toMatchObject({
      tone: 'critical',
      state: '后端总览 故障',
    })
  })

  it('keeps the online count unknown when one heartbeat cannot be qualified under a healthy global snapshot', () => {
    const healthy = sources('healthy')
    const [first, ...rest] = healthy.connections
    if (first === undefined) throw new Error('an exchange expected')
    const verdict = verdictOf({
      ...allFine,
      sources: {
        ...healthy,
        connections: [{ ...first, connected: undefined, stale: undefined }, ...rest],
      },
    })
    expect(verdict.tone).toBe('unknown')
    expect(verdict.criteria.find((criterion) => criterion.id === 'sources')).toMatchObject({ figure: '暂无读数' })
    expect(verdict.criteria.find((criterion) => criterion.id === 'pipeline')).toMatchObject({ tone: 'unknown' })
  })

  it('puts anything critical first: a failed pipeline, a quality alert or a critical alert', () => {
    expect(verdictOf({ ...allFine, pipeline: pipeline('failed') }).headline).toBe('有问题需要立即处理')
    expect(verdictOf({ ...allFine, incident: incident('alert') }).tone).toBe('critical')
    expect(verdictOf({ ...allFine, backlog: backlog(3, 1) }).tone).toBe('critical')
  })

  it('never calls a criterion it could not read normal', () => {
    const verdict = verdictOf({ ...allFine, pipeline: undefined, sources: sources('unknown') })
    expect(verdict.tone).toBe('unknown')
    expect(verdict.headline).toBe('部分状态无法确认')
    expect(verdict.headline).not.toContain('正常')
    expect(verdict.detail).toBe('数据链路状态未知，行情源证据不可用')
  })

  it('treats a stage that is still starting as needing attention, not as fine', () => {
    expect(verdictOf({ ...allFine, pipeline: pipeline('starting') }).detail).toBe('数据链路中 Flink 启动中')
  })

  it('agrees with the status center: an exchange down flags the pipeline even while coverage holds', () => {
    const one = sources('healthy')
    const [first, ...rest] = one.connections
    if (first === undefined) throw new Error('an exchange expected')
    const verdict = verdictOf({
      ...allFine,
      sources: { ...one, connections: [{ ...first, connected: false }, ...rest] },
    })
    expect(verdict.criteria.find((criterion) => criterion.id === 'pipeline')).toMatchObject({
      tone: 'warning',
      state: '采集 2 / 3 个交易所在线',
    })
    expect(verdict.criteria.find((criterion) => criterion.id === 'sources')?.tone).toBe('ok')
    expect(verdict.headline).toBe('有 1 项需要关注')
  })

  it('does not call the exchanges down when the backend says its evidence is not available', () => {
    const verdict = verdictOf({
      ...allFine,
      sources: {
        ...sources('unknown'),
        connections: sources('unknown').connections.map(({ name, lastSeenAgeMs, activeSymbols }) => ({
          name,
          connected: false,
          stale: false,
          lastSeenAgeMs,
          activeSymbols,
        })),
      },
    })
    expect(verdict.criteria.find((criterion) => criterion.id === 'pipeline')?.tone).toBe('unknown')
    expect(verdict.criteria.find((criterion) => criterion.id === 'sources')).toMatchObject({
      tone: 'unknown',
      figure: '暂无读数',
    })
    expect(verdict.tone).toBe('unknown')
  })
})
