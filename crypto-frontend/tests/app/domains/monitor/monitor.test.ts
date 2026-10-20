import { describe, expect, it } from 'vitest'

import {
  pipelineOverviewOf,
  qualityIncidentOf,
  qualitySnapshotOf,
  remediationOf,
  sourcesHealthOf,
  trendOf,
} from '@/domains/monitor/api/dto'
import { explainReason, missingJobs } from '@/domains/monitor'
import { stageHealthOf } from '@/domains/monitor/model/pipeline'
import { incidentStateOf, lifecycleOf } from '@/domains/monitor/model/quality'
import { sourcesStatusOf } from '@/domains/monitor/model/sources'
import { sample, type SampleName } from '@test/fixtures/samples'

/** The `data` of an enveloped sample, or the whole body of a bare one. */
function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : body
}

describe('pipeline overview', () => {
  it('reads each stage with its rate, backlog and freshness', () => {
    const overview = pipelineOverviewOf(dataOf('monitor/overview.ok'))
    expect(overview.health).toBe('ok')
    expect(overview.at).toBe(1_760_753_100_000)
    expect(overview.kafka).toEqual({
      health: 'ok',
      ratePerSecond: 228.83,
      lag: 0,
      lastMessageAt: 1_760_753_099_000,
    })
    expect(overview.flink?.runningRequiredJobs).toHaveLength(7)
    expect(overview.flink?.lastCheckpointAt).toBe(1_760_753_040_000)
    expect(overview.clickhouse).toEqual({
      health: 'ok',
      writesPerSecond: 52,
      recordsWritten: 390_677,
      lastWriteAt: 1_760_753_098_000,
    })
  })

  it('names the required Flink jobs that are not running [B-D7-10]', () => {
    const overview = pipelineOverviewOf(dataOf('monitor/overview.flink-short'))
    expect(overview.flink?.health).toBe('degraded')
    expect(overview.flink === undefined ? [] : missingJobs(overview.flink)).toEqual([
      'Dq Diagnostic & Self-Healing Job',
      'Cross Source Validator — Multi-Exchange Price Verification',
    ])
  })

  it('leaves a stage it cannot read unknown without failing the others', () => {
    const overview = pipelineOverviewOf({ kafka: 'down', flink: { status: 42 }, timestamp: -1, status: 'ERROR' })
    expect(overview.kafka).toBeUndefined()
    expect(overview.flink?.health).toBe('unknown')
    expect(overview.flink?.requiredJobs).toEqual([])
    expect(overview.clickhouse).toBeUndefined()
    expect(overview.at).toBeUndefined()
    expect(overview.health).toBe('failed')
  })

  it('refuses a body that is not an object', () => {
    expect(() => pipelineOverviewOf([])).toThrow(TypeError)
    expect(() => pipelineOverviewOf(null)).toThrow(TypeError)
  })

  it.each([
    ['RUNNING', 'ok'],
    ['healthy', 'ok'],
    ['STARTING', 'starting'],
    ['DEGRADED', 'degraded'],
    ['DISCONNECTED', 'degraded'],
    ['STOPPED', 'degraded'],
    ['ERROR', 'failed'],
    ['FAILED', 'failed'],
    ['UNKNOWN', 'unknown'],
    [undefined, 'unknown'],
  ] as const)('maps a stage status %s to %s', (status, health) => {
    expect(stageHealthOf(status)).toBe(health)
  })
})

describe('source health', () => {
  it('reads coverage, symbol counts and each exchange in name order', () => {
    const sources = sourcesHealthOf(dataOf('monitor/sources.degraded'))
    expect(sources).toMatchObject({
      status: 'degraded',
      coverage: 0.3077,
      minHealthyCoverage: 0.666,
      healthySymbols: 4,
      degradedSymbols: 9,
      activeSymbols: 13,
      at: 1_760_753_100_000,
    })
    expect(sources.connections.map((connection) => connection.name)).toEqual(['binance', 'bybit', 'okx'])
    expect(sources.connections[1]).toEqual({
      name: 'bybit',
      connected: true,
      stale: false,
      lastSeenAgeMs: 2400,
      activeSymbols: 4,
    })
  })

  it('says unknown when the backend says its own evidence is not available', () => {
    expect(sourcesStatusOf('HEALTHY', false)).toBe('unknown')
    expect(sourcesStatusOf('HEALTHY', true)).toBe('healthy')
    expect(sourcesStatusOf('STARTING', undefined)).toBe('starting')
    expect(sourcesStatusOf('SOMETHING', true)).toBe('unknown')
  })

  it('keeps a connection state it cannot read unknown rather than offline', () => {
    const sources = sourcesHealthOf({ selectedSourceConnectivity: { okx: { connected: 'yes' } } })
    expect(sources.connections).toEqual([
      { name: 'okx', connected: undefined, stale: undefined, lastSeenAgeMs: undefined, activeSymbols: undefined },
    ])
  })
})

describe('data quality', () => {
  it('reads the rates, deriving coverage from the missing rate only when it is absent', () => {
    expect(qualitySnapshotOf(dataOf('monitor/dq.ok'))).toEqual({
      avgScore: 0.975,
      missingRate: 0,
      outlierRate: 0,
      coverage: 1,
      at: 1_760_753_100_000,
    })
    expect(qualitySnapshotOf({ missingRate: 0.25 }).coverage).toBe(0.75)
    expect(qualitySnapshotOf({ avgScore: 1.4, missingRate: -1 })).toMatchObject({
      avgScore: undefined,
      coverage: undefined,
    })
  })

  it('reads a trend newest first into points oldest first, as UTC minutes [B-D7-04]', () => {
    const points = trendOf('avg_score')(dataOf('monitor/dq-trend.ok'))
    expect(points.map((point) => point.at)).toEqual(
      ['01', '02', '03', '04', '05'].map((minute) => Date.parse(`2026-10-18T02:${minute}:00Z`)),
    )
    expect(points.at(-1)?.value).toBe(0.9916)
    expect(trendOf('avg_score')([])).toEqual([])
  })

  it('leaves out trend rows without a readable time or value, and refuses a body that is not a list', () => {
    const points = trendOf('global_coverage')([
      { ts: '2026-10-18T02:00:00', global_coverage: 0.5 },
      { ts: 'later', global_coverage: 0.5 },
      { ts: '2026-10-18T02:01:00+08:00', global_coverage: 2 },
      { ts: '2026-10-17T18:02:00-08:00', global_coverage: 0.25 },
      'row',
    ])
    expect(points).toEqual([
      { at: Date.parse('2026-10-18T02:00:00Z'), value: 0.5 },
      { at: Date.parse('2026-10-18T02:02:00Z'), value: 0.25 },
    ])
    expect(() => trendOf('avg_score')({ data: [] })).toThrow(TypeError)
  })

  it('reads the incident: state, lifecycle, whether someone has to act, and why', () => {
    expect(qualityIncidentOf(dataOf('monitor/incident.watch'))).toEqual({
      state: 'watch',
      severity: 'MEDIUM',
      lifecycle: 'open',
      operatorActionRequired: true,
      reasons: ['sourceHealth=DEGRADED,coverage=0.3077,degradedSymbols=9'],
      quarantined: 0,
      at: 1_760_753_040_000,
    })
    expect(qualityIncidentOf({ status: 'NEW', statusReason: 'x' })).toMatchObject({
      state: 'unknown',
      lifecycle: 'unknown',
      operatorActionRequired: undefined,
      reasons: ['x'],
    })
  })

  it('reads the remediation in force', () => {
    expect(remediationOf(dataOf('monitor/remediation.none'))).toEqual({
      active: false,
      action: 'NONE',
      reason: 'stable',
      expireAt: 1_760_753_400_000,
      impactedSymbols: [],
    })
  })
})

describe('explainReason [B-D7-16]', () => {
  it.each([
    ['stable', '稳定'],
    ['not-evaluated-yet', '等待评估'],
    ['ack-pending', '等待人工确认'],
    ['', '未说明原因'],
    ['sourceHealth=DEGRADED,coverage=0.3077,degradedSymbols=9', '行情源降级，覆盖率 30.8%，9 个交易对降级'],
    ['primaryEvidence=unavailable,error=timeout', '核心证据不可用'],
    ['primaryEvidence=stale', '核心证据状态异常'],
    ['phase=OPEN,status=WATCH,ack-pending', '等待人工确认'],
  ])('puts %s into words', (reason, text) => {
    expect(explainReason(reason)).toBe(text)
  })

  it('leaves out a count of degraded pairs that is not a whole number', () => {
    expect(explainReason('degradedSymbols=many,coverage=0.5')).toBe('覆盖率 50.0%')
  })

  it('never shows the backend’s field names, even for clauses it does not know', () => {
    const text = explainReason('releaseGateDqQuarantine=missing,sourceHealth=WEIRD,coverage=abc')
    expect(text).toBe('行情源状态未知')
    expect(explainReason('releaseGateDqQuarantine=missing')).toBe('原因暂无法解读')
  })
})

describe('quality incident states [B-D7-16]', () => {
  it.each([
    ['PASS', 'pass'],
    ['watch', 'watch'],
    ['ALERT', 'alert'],
    ['Starting', 'starting'],
    ['RECOVERING', 'unknown'],
    [undefined, 'unknown'],
  ] as const)('reads the status %s as %s', (status, state) => {
    expect(incidentStateOf(status)).toBe(state)
  })

  it.each([
    ['OPEN', 'open'],
    ['acked', 'acknowledged'],
    ['ACKNOWLEDGED', 'acknowledged'],
    ['CLOSED', 'closed'],
    ['resolved', 'closed'],
    ['SNOOZED', 'unknown'],
    [undefined, 'unknown'],
  ] as const)('reads the lifecycle %s as %s', (status, lifecycle) => {
    expect(lifecycleOf(status)).toBe(lifecycle)
  })
})
