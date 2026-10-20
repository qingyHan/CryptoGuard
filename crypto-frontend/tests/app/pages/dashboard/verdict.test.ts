import { describe, expect, it } from 'vitest'

import type { AlertStatistics } from '@/domains/alerts'
import type { PipelineOverview, QualityIncident, SourcesHealth } from '@/domains/monitor'
import { verdictOf, type VerdictInput } from '@/pages/dashboard/verdict'

const pipeline = (health: PipelineOverview['health']): PipelineOverview => ({
  at: 1,
  health,
  kafka: { health: 'ok', ratePerSecond: 228.8, lag: 0, lastMessageAt: 1 },
  flink: undefined,
  clickhouse: undefined,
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

const statistics = (open: number, critical = 0, high = 0): AlertStatistics => ({
  open,
  critical,
  high,
  unread: 0,
  total: open,
})

const allFine: VerdictInput = {
  pipeline: pipeline('ok'),
  incident: incident('pass'),
  quality: { avgScore: 0.975, missingRate: 0, outlierRate: 0, coverage: 1, at: 1 },
  sources: sources('healthy'),
  statistics: statistics(0),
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
      statistics: statistics(10, 0, 2),
    })
    expect(verdict.tone).toBe('warning')
    expect(verdict.headline).toBe('有 3 项需要关注')
    expect(verdict.detail).toBe('数据质量观察中，9 个交易对覆盖不足，10 条预警待处理')
  })

  it('puts anything critical first: a failed pipeline, a quality alert or a critical alert', () => {
    expect(verdictOf({ ...allFine, pipeline: pipeline('failed') }).headline).toBe('有问题需要立即处理')
    expect(verdictOf({ ...allFine, incident: incident('alert') }).tone).toBe('critical')
    expect(verdictOf({ ...allFine, statistics: statistics(3, 1) }).tone).toBe('critical')
  })

  it('never calls a criterion it could not read normal', () => {
    const verdict = verdictOf({ ...allFine, pipeline: undefined, sources: sources('unknown') })
    expect(verdict.tone).toBe('unknown')
    expect(verdict.headline).toBe('部分状态无法确认')
    expect(verdict.headline).not.toContain('正常')
    expect(verdict.detail).toBe('数据链路状态未知，行情源证据不可用')
  })

  it('treats a stage that is still starting as needing attention, not as fine', () => {
    expect(verdictOf({ ...allFine, pipeline: pipeline('starting') }).detail).toBe('数据链路正在启动')
  })
})
