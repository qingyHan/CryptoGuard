import { describe, expect, it } from 'vitest'

import { pipelineOverviewOf, sourcesHealthOf } from '@/domains/monitor/api/dto'
import { qualityIncidentOf, qualitySnapshotOf, remediationOf, trendOf } from '@/domains/monitor/api/quality-dto'
import { explainReason, missingJobs, serviceReadings, summarize, type SourcesHealth } from '@/domains/monitor'
import { latencyFrom, latencyText } from '@/domains/monitor/model/latency'
import { stageHealthOf } from '@/domains/monitor/model/pipeline'
import { incidentStateOf, lifecycleOf } from '@/domains/monitor/model/quality'
import { sourcesStatusOf } from '@/domains/monitor/model/sources'
import { sample, type SampleName } from '@test/fixtures/samples'
import { measureSnapshot } from '@test/fixtures/dq-control'

/** The `data` of an enveloped sample, or the whole body of a bare one. */
/** An overview whose ClickHouse stage has `status` and `lastWriteTime`, taken at a fixed moment. */
const overviewWith = (status: string, lastWriteTime: number | null): unknown => ({
  timestamp: 1_760_753_100_000,
  status: 'DEGRADED',
  clickhouse: { status, writesPerSecond: 0, recordsWritten: 0, lastWriteTime },
})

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
    expect(overview.flink?.klineOutputRatePerSecond).toBe(4.15)
    expect(overview.flink?.lastCheckpointAt).toBe(1_760_753_040_000)
    expect(overview.clickhouse).toEqual({
      health: 'ok',
      writesPerSecond: 52,
      recordsWritten: 390_677,
      writeObservationTables: ['kline_data', 'trade_details', 'ads_dq_event_quarantine'],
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

  it.each([
    [undefined, 5, undefined],
    ['OTHER_SCOPE', 5, undefined],
    ['FLINK_KLINE_1M_OUTPUT_OBSERVATIONS', null, undefined],
    ['FLINK_KLINE_1M_OUTPUT_OBSERVATIONS', -1, undefined],
    ['FLINK_KLINE_1M_OUTPUT_OBSERVATIONS', 0, 0],
  ])('reads the Flink K-line rate for scope %s and value %s', (observationScope, recordsPerSecond, expected) => {
    const overview = pipelineOverviewOf({ flink: { status: 'RUNNING', observationScope, recordsPerSecond } })
    expect(overview.flink).toMatchObject({ health: 'ok', klineOutputRatePerSecond: expected })
  })

  it('keeps a missing or malformed ClickHouse write scope unknown instead of inventing monitored tables', () => {
    expect(pipelineOverviewOf(overviewWith('RUNNING', null)).clickhouse?.writeObservationTables).toEqual([])
    expect(
      pipelineOverviewOf({ clickhouse: { status: 'RUNNING', writeObservationTables: ['kline_data', null] } }).clickhouse
        ?.writeObservationTables,
    ).toEqual([])
  })

  it('reads the write time the backend sends, and none when it sends none (FR-06)', () => {
    // Without any write the backend sends no time and calls the stage unknown.
    const none = pipelineOverviewOf(overviewWith('UNKNOWN', null)).clickhouse
    expect(none?.lastWriteAt).toBeUndefined()
    expect(none?.health).toBe('unknown')
    // Writes that stopped over two minutes ago: degraded, and the last write stands.
    const stale = pipelineOverviewOf(overviewWith('DEGRADED', 1_760_752_000_000)).clickhouse
    expect(stale?.lastWriteAt).toBe(1_760_752_000_000)
    expect(stale?.health).toBe('degraded')
    expect(pipelineOverviewOf(overviewWith('RUNNING', 1_760_753_099_990)).clickhouse?.lastWriteAt).toBe(
      1_760_753_099_990,
    )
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

  it('says unknown when the backend says its own evidence is not available [A-W7-17→M51]', () => {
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

  it('reads the backend’s nothing-measured answer as unknown, not a perfect run (FR-48)', () => {
    expect(qualitySnapshotOf(dataOf('monitor/dq.unmeasured'))).toEqual({
      avgScore: undefined,
      missingRate: undefined,
      outlierRate: undefined,
      coverage: undefined,
      at: 1_793_700_000_000,
    })
    // A measured score of 0 is a reading now: the backend sends none when nothing was measured.
    expect(qualitySnapshotOf({ avgScore: 0, missingRate: 0.2, outlierRate: 0 })).toMatchObject({
      avgScore: 0,
      missingRate: 0.2,
      coverage: 0.8,
    })
  })

  it('reads every row of the quality trend: minutes without scores have no row (FR-48)', () => {
    expect(
      trendOf('avg_score')([
        { ts: '2026-10-18T02:00:00', avg_score: 0.98 },
        { ts: '2026-10-18T02:02:00', avg_score: 0 },
      ]),
    ).toEqual([
      { at: Date.parse('2026-10-18T02:00:00Z'), value: 0.98 },
      { at: Date.parse('2026-10-18T02:02:00Z'), value: 0 },
    ])
    // Coverage of 0 is a real reading.
    expect(trendOf('global_coverage')([{ ts: '2026-10-18T02:00:00', global_coverage: 0 }])).toHaveLength(1)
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
    expect(remediationOf(dataOf('monitor/remediation.none'))).toMatchObject({
      active: false,
      action: 'NONE',
      reason: 'stable',
      expireAt: 1_760_753_400_000,
      impactedSymbols: [],
      measures: [],
    })
  })

  it('keeps measured symbol observations separate from execution targets and rejects a broken object list', () => {
    const plan = measureSnapshot(
      [{ kind: 'REDUCE_LOAD', exchange: '', suppressedSymbols: [], issuedAt: 1000, expireAt: 5000 }],
      {
        impactedSymbols: [{ std_symbol: 'BTC-USDT', rejected_count: 7 }, { std_symbol: 'ETH-USDT' }],
      },
    )
    expect(remediationOf(plan)).toMatchObject({
      action: 'REDUCE_LOAD',
      suppressedSymbols: [],
      impactedSymbols: [
        { symbol: 'BTC-USDT', rejectedCount: 7 },
        { symbol: 'ETH-USDT', rejectedCount: undefined },
      ],
    })
    expect(() => remediationOf({ ...plan, impactedSymbols: ['BTC-USDT'] })).toThrow(TypeError)
    expect(() => remediationOf({ ...plan, impactedSymbols: [{}] })).toThrow(TypeError)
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
    ['MITIGATING', 'mitigating'],
    ['RECOVERING', 'recovering'],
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

/** Names a source the way people know it, so the readings can be checked without the market domain. */
const upper = (source: string): string => source.toUpperCase()

describe('service readings, the one health mapping the dashboard and the status center share', () => {
  it('reads every service as fine when the pipeline runs and every exchange is up', () => {
    const readings = serviceReadings(
      pipelineOverviewOf(dataOf('monitor/overview.ok')),
      sourcesHealthOf(dataOf('monitor/sources.healthy')),
      upper,
    )
    expect(readings.map(({ id, tone, state }) => [id, tone, state])).toEqual([
      ['collector', 'ok', '3 / 3 个交易所在线'],
      ['kafka', 'ok', '运行中'],
      ['flink', 'ok', '运行中'],
      ['clickhouse', 'ok', '运行中'],
      ['coverage', 'ok', '覆盖充足'],
    ])
    expect(readings.find((reading) => reading.id === 'kafka')?.figure).toBe('229 条/秒 · 0 条积压')
    expect(readings.find((reading) => reading.id === 'flink')?.figure).toBe('作业 7 / 7')
    expect(readings.every((reading) => reading.reason === undefined)).toBe(true)
    expect(summarize(readings.map((reading) => reading.tone))).toEqual({ tone: 'ok', troubled: 0, unknown: 0 })
  })

  it('names what is wrong: jobs not running, an exchange with a late heartbeat, symbols short of sources', () => {
    const readings = serviceReadings(
      pipelineOverviewOf(dataOf('monitor/overview.flink-short')),
      sourcesHealthOf(dataOf('monitor/sources.degraded')),
      upper,
    )
    const byId = new Map(readings.map((reading) => [reading.id, reading]))
    expect(byId.get('flink')?.reason).toMatch(/^未运行：/)
    expect(byId.get('flink')?.figure).toBe('作业 5 / 7')
    expect(byId.get('collector')).toMatchObject({ tone: 'ok', state: '3 / 3 个交易所在线', reason: undefined })
    expect(byId.get('coverage')).toMatchObject({
      tone: 'warning',
      state: '覆盖不足',
      figure: '覆盖率 30.8%',
      reason: '9 个交易对的来源不足',
    })
  })

  it.each(['failed', 'degraded', 'unknown'] as const)(
    'preserves an aggregate %s reading beyond healthy visible infrastructure stages',
    (health) => {
      const overview = pipelineOverviewOf(dataOf('monitor/overview.ok'))
      const readings = serviceReadings({ ...overview, health }, undefined, upper)
      expect(readings.find((reading) => reading.id === 'overview')).toMatchObject({
        state: health === 'failed' ? '故障' : health === 'degraded' ? '降级' : '状态未知',
        reason: '请核对后端基础设施与任务协调状态',
      })
    },
  )

  it('does not duplicate an aggregate problem already expressed by a visible stage', () => {
    const overview = pipelineOverviewOf(dataOf('monitor/overview.flink-short'))
    expect(serviceReadings(overview, undefined, upper).some((reading) => reading.id === 'overview')).toBe(false)
  })

  it('tells an exchange whose heartbeat is late from one that is down, and calls the collector broken when none is up', () => {
    const sources = sourcesHealthOf(dataOf('monitor/sources.healthy'))
    const [binance, bybit, okx] = sources.connections
    if (binance === undefined || bybit === undefined || okx === undefined) throw new Error('three exchanges expected')
    // As the backend reports them: a late heartbeat is never connected, and neither is an exchange that quotes nothing.
    const partly: SourcesHealth = {
      ...sources,
      connections: [binance, { ...bybit, connected: false, stale: true }, { ...okx, connected: false, stale: false }],
    }
    expect(serviceReadings(undefined, partly, upper)[0]).toMatchObject({
      tone: 'warning',
      state: '1 / 3 个交易所在线',
      reason: 'OKX 离线 · BYBIT 心跳超时',
    })
    const none: SourcesHealth = {
      ...sources,
      connections: sources.connections.map(({ name, lastSeenAgeMs, activeSymbols }) => ({
        name,
        connected: false,
        stale: false,
        lastSeenAgeMs,
        activeSymbols,
      })),
    }
    expect(serviceReadings(undefined, none, upper)[0]?.tone).toBe('critical')
  })

  it('reads the collector as unknown, not as every exchange offline, when the backend says its evidence is not available [A-W7-17→M51]', () => {
    const unavailable = sourcesHealthOf(dataOf('monitor/sources.unavailable'))
    expect(unavailable.connections.every((connection) => connection.connected === false)).toBe(true)
    const readings = serviceReadings(undefined, unavailable, upper)
    expect(readings[0]).toMatchObject({ tone: 'unknown', state: '证据不可用' })
    expect(readings[0]?.reason).not.toMatch(/离线/)
    expect(readings[4]).toMatchObject({ tone: 'unknown', state: '证据不可用' })
    expect(summarize([readings[0]?.tone ?? 'ok', readings[4]?.tone ?? 'ok'])).toMatchObject({ troubled: 0, unknown: 2 })
  })

  it('reads a connection the backend says nothing about as unknown', () => {
    const sources = sourcesHealthOf(dataOf('monitor/sources.healthy'))
    const [binance, ...rest] = sources.connections
    if (binance === undefined) throw new Error('an exchange expected')
    const silent: SourcesHealth = { ...sources, connections: [{ ...binance, connected: undefined }, ...rest] }
    expect(serviceReadings(undefined, silent, upper)[0]).toMatchObject({
      tone: 'unknown',
      state: '在线数量未知',
      reason: 'BINANCE 状态未知',
    })
  })

  it.each([
    [{ status: 'STARTING' }, undefined, undefined, undefined],
    [{ status: 'RUNNING', lag: 0, consumerLagStatus: 'NO_OFFSETS' }, undefined, undefined, undefined],
    [
      { status: 'RUNNING', messagesPerSecond: 0, consumerLag: 0, consumerLagStatus: 'OBSERVED' },
      0,
      0,
      '0 条/秒 · 0 条积压',
    ],
    [{ status: 'ERROR', messagesPerSecond: 0, lag: 0 }, undefined, undefined, undefined],
    [{ status: 'ERROR', consumerLag: 0, consumerLagStatus: 'OBSERVED' }, undefined, 0, '0 条积压'],
  ])('uses only measured Kafka rates and backlog from %j', (kafka, ratePerSecond, lag, figure) => {
    const overview = pipelineOverviewOf({ kafka })
    expect(overview.kafka).toMatchObject({ ratePerSecond, lag })
    const reading = serviceReadings(overview, undefined, upper).find((item) => item.id === 'kafka')
    expect(reading?.figure).toBe(figure)
  })

  it('shows no unmeasured write rate for a failed ClickHouse stage', () => {
    const overview = pipelineOverviewOf(dataOf('monitor/overview.ok'))
    const { clickhouse } = overview
    if (clickhouse === undefined) throw new Error('ClickHouse stage expected')
    const failed = {
      ...overview,
      clickhouse: { ...clickhouse, health: 'failed' as const, writesPerSecond: 0 },
    }
    const readings = serviceReadings(failed, undefined, upper)
    expect(readings.find((reading) => reading.id === 'clickhouse')).toMatchObject({
      tone: 'critical',
      figure: undefined,
    })
  })

  it('reads a service it has nothing on as unknown, never as fine', () => {
    const readings = serviceReadings(undefined, undefined, upper)
    expect(readings.map((reading) => [reading.tone, reading.state])).toEqual([
      ['unknown', '状态未知'],
      ['unknown', '状态未知'],
      ['unknown', '状态未知'],
      ['unknown', '状态未知'],
      ['unknown', '状态未知'],
    ])
    const unavailable: SourcesHealth = { ...sourcesHealthOf(dataOf('monitor/sources.healthy')), status: 'unknown' }
    expect(serviceReadings(undefined, unavailable, upper)[4]).toMatchObject({ tone: 'unknown', state: '证据不可用' })
  })

  it('sums the services up by the worst of them: broken, then needing a look, then unknown', () => {
    expect(summarize(['ok', 'warning', 'unknown', 'critical'])).toEqual({ tone: 'critical', troubled: 2, unknown: 1 })
    expect(summarize(['ok', 'unknown', 'warning'])).toEqual({ tone: 'warning', troubled: 1, unknown: 1 })
    expect(summarize(['ok', 'unknown'])).toEqual({ tone: 'unknown', troubled: 0, unknown: 1 })
  })
})

/** Each service's tone, by its id. */
const tones = (readings: ReturnType<typeof serviceReadings>): Record<string, string> =>
  Object.fromEntries(readings.map((reading) => [reading.id, reading.tone]))

describe('service readings · sources apart from the infrastructure', () => {
  it('leaves Kafka, Flink and ClickHouse running while the sources are degraded, and reads everything fine again once the sources recover [A-W7-14] [A-W7-15]', () => {
    const pipeline = pipelineOverviewOf(dataOf('monitor/overview.ok'))
    const degraded = serviceReadings(pipeline, sourcesHealthOf(dataOf('monitor/sources.degraded')), upper)
    expect(tones(degraded)).toEqual({
      collector: 'ok',
      kafka: 'ok',
      flink: 'ok',
      clickhouse: 'ok',
      coverage: 'warning',
    })

    const recovered = serviceReadings(pipeline, sourcesHealthOf(dataOf('monitor/sources.healthy')), upper)
    expect(Object.values(tones(recovered))).toEqual(['ok', 'ok', 'ok', 'ok', 'ok'])
    expect(summarize(recovered.map((reading) => reading.tone))).toEqual({ tone: 'ok', troubled: 0, unknown: 0 })
  })
})

describe('pipeline latency', () => {
  it('reads both figures and the alert figure’s sample count', () => {
    expect(latencyFrom(dataOf('monitor/latency.ok'))).toEqual({
      toFusedP95Ms: 4051,
      toAlertP95Ms: 16_980,
      alertSamples: 6,
    })
  })

  it('reads the backend’s missing figures as unknown, and a measured 0 as 0 (FR-49)', () => {
    expect(latencyFrom(dataOf('monitor/latency.unmeasured'))).toEqual({
      toFusedP95Ms: undefined,
      toAlertP95Ms: undefined,
      alertSamples: 0,
    })
    expect(latencyFrom({ sourceToAlertP95Ms: -1 }).toAlertP95Ms).toBeUndefined()
    expect(latencyFrom({ sourceToFusedP95Ms: 0 }).toFusedP95Ms).toBe(0)
    expect(() => latencyFrom([])).toThrow(TypeError)
  })

  it('writes milliseconds, seconds and minutes; unknown as 「未采集」', () => {
    expect([undefined, 849.6, 1_240, 125_000].map(latencyText)).toEqual(['未采集', '850 ms', '1.2 s', '2.1 min'])
  })
})
