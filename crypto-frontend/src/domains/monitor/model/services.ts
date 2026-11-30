/**
 * The one reading of how each monitored service stands, shared by every place that shows it (the
 * dashboard and the shell's status center), so the same backend answer never reads two ways. A
 * service the backend leaves out, or describes in a way that cannot be read, is `unknown`; nothing is
 * assumed fine.
 */
import { formatNumber } from '@/shared/lib/format'

import { missingJobs, type PipelineOverview, type StageHealth } from './pipeline'
import type { SourcesHealth, SourcesStatus } from './sources'

/** How a service stands, as a colour: fine, needs a look, broken, or cannot be told. */
export type HealthTone = 'ok' | 'warning' | 'critical' | 'unknown'

export const STAGE_TONE: Readonly<Record<StageHealth, HealthTone>> = {
  ok: 'ok',
  starting: 'warning',
  degraded: 'warning',
  failed: 'critical',
  unknown: 'unknown',
}

export const STAGE_TEXT: Readonly<Record<StageHealth, string>> = {
  ok: '运行中',
  starting: '启动中',
  degraded: '降级',
  failed: '故障',
  unknown: '状态未知',
}

const SOURCES_TONE: Readonly<Record<SourcesStatus, HealthTone>> = {
  healthy: 'ok',
  degraded: 'warning',
  starting: 'unknown',
  unknown: 'unknown',
}

/**
 * One exchange's connection as the backend judged it (SourceHealthEvidenceService): connected only
 * when the evidence is current, the exchange quotes some pair and its heartbeat satisfies the
 * backend's configured age limit. Missing or future heartbeats leave connectivity unknown.
 * - up: connected;
 * - late: its heartbeat exceeds the backend's age limit;
 * - down: not connected though its heartbeat is recent (no pair quoted);
 * - unknown: the evidence is not available, or the backend says nothing about it.
 */
export type ConnectionState = 'up' | 'late' | 'down' | 'unknown'

export const CONNECTION_TEXT: Readonly<Record<ConnectionState, string>> = {
  up: '在线',
  late: '心跳超时',
  down: '离线',
  unknown: '状态未知',
}

export function connectionStateOf(
  connection: SourcesHealth['connections'][number],
  sources: SourcesHealth,
): ConnectionState {
  if (sources.status === 'unknown' || connection.connected === undefined) return 'unknown'
  if (connection.connected) return 'up'
  return connection.stale === true ? 'late' : 'down'
}

/**
 * The collector is fine when every exchange is up and broken when none is; it needs a look when some
 * are not, and cannot be told when the evidence is not available.
 */
function collectorToneOf(sources: SourcesHealth | undefined): HealthTone {
  if (sources === undefined || sources.connections.length === 0) return 'unknown'
  const states = sources.connections.map((connection) => connectionStateOf(connection, sources))
  if (states.includes('unknown')) return 'unknown'
  const up = states.filter((state) => state === 'up').length
  if (up === states.length) return 'ok'
  return up === 0 ? 'critical' : 'warning'
}

type ServiceId = 'collector' | 'kafka' | 'flink' | 'clickhouse' | 'coverage' | 'overview'

export interface ServiceReading {
  id: ServiceId
  label: string
  tone: HealthTone
  /** The state in a few words. */
  state: string
  /** The figure behind the state, when there is one. */
  figure: string | undefined
  /** Why the service is not fine, in words; undefined when it is fine or nothing more is known. */
  reason: string | undefined
}

const count = (value: number | undefined, unit: string): string | undefined =>
  value === undefined ? undefined : `${formatNumber(value, 0)} ${unit}`

const joined = (...parts: (string | undefined)[]): string | undefined => {
  const present = parts.filter((part) => part !== undefined)
  return present.length === 0 ? undefined : present.join(' · ')
}

function collectorReading(sources: SourcesHealth | undefined, nameOf: (source: string) => string): ServiceReading {
  const base = { id: 'collector', label: '采集' } as const
  const tone = collectorToneOf(sources)
  if (sources === undefined || sources.connections.length === 0) {
    return { ...base, tone, state: '状态未知', figure: undefined, reason: undefined }
  }
  if (sources.status === 'unknown') {
    return {
      ...base,
      tone,
      state: '证据不可用',
      figure: undefined,
      reason: '后端的行情源证据已过期或不可用，各交易所的连接无法判断',
    }
  }
  const states = sources.connections.map((connection) => ({
    name: nameOf(connection.name),
    state: connectionStateOf(connection, sources),
  }))
  const named = (state: ConnectionState): string | undefined => {
    const names = states.filter((each) => each.state === state).map((each) => each.name)
    return names.length === 0 ? undefined : `${names.join('、')} ${CONNECTION_TEXT[state]}`
  }
  const up = states.filter((each) => each.state === 'up').length
  return {
    ...base,
    tone,
    state: states.some((each) => each.state === 'unknown')
      ? '在线数量未知'
      : `${String(up)} / ${String(states.length)} 个交易所在线`,
    figure: undefined,
    reason: joined(named('down'), named('late'), named('unknown')),
  }
}

function coverageReading(sources: SourcesHealth | undefined): ServiceReading {
  const base = { id: 'coverage', label: '行情源覆盖' } as const
  if (sources === undefined)
    return { ...base, tone: 'unknown', state: '状态未知', figure: undefined, reason: undefined }
  const figure = sources.coverage === undefined ? undefined : `覆盖率 ${(sources.coverage * 100).toFixed(1)}%`
  const STATE: Readonly<Record<SourcesStatus, string>> = {
    healthy: '覆盖充足',
    degraded: '覆盖不足',
    starting: '正在启动',
    unknown: '证据不可用',
  }
  const reason =
    sources.status === 'degraded' && sources.degradedSymbols !== undefined
      ? `${String(sources.degradedSymbols)} 个交易对的来源不足`
      : undefined
  return { ...base, tone: SOURCES_TONE[sources.status], state: STATE[sources.status], figure, reason }
}

function stage(
  id: 'kafka' | 'flink' | 'clickhouse' | 'overview',
  label: string,
  health: StageHealth | undefined,
  figure: string | undefined,
  reason: string | undefined,
): ServiceReading {
  return {
    id,
    label,
    tone: health === undefined ? 'unknown' : STAGE_TONE[health],
    state: health === undefined ? '状态未知' : STAGE_TEXT[health],
    figure,
    reason,
  }
}

/**
 * Each monitored service, in the order data flows through them: the collector's exchange connections,
 * Kafka, Flink, ClickHouse, and how many symbols have enough sources. `nameOf` turns a source's
 * backend name (`okx`) into the name people know (`OKX`).
 */
export function serviceReadings(
  pipeline: PipelineOverview | undefined,
  sources: SourcesHealth | undefined,
  nameOf: (source: string) => string,
): ServiceReading[] {
  const { kafka, flink, clickhouse } = pipeline ?? {}
  const missing = flink === undefined ? [] : missingJobs(flink)
  const stages = [
    stage(
      'kafka',
      'Kafka',
      kafka?.health,
      // A failed stage reports zeros it did not measure (DataFlowMonitorService); they are not shown.
      kafka?.health === 'failed'
        ? undefined
        : joined(count(kafka?.ratePerSecond, '条/秒'), count(kafka?.lag, '条积压')),
      undefined,
    ),
    stage(
      'flink',
      'Flink',
      flink?.health,
      flink === undefined
        ? undefined
        : `作业 ${String(flink.runningRequiredJobs.length)} / ${String(flink.requiredJobs.length)}`,
      joined(
        missing.length === 0 ? undefined : `未运行：${missing.join('、')}`,
        flink?.failedJobs === undefined || flink.failedJobs === 0
          ? undefined
          : `${String(flink.failedJobs)} 个作业失败`,
        flink?.restartingJobs === undefined || flink.restartingJobs === 0
          ? undefined
          : `${String(flink.restartingJobs)} 个作业重启中`,
      ),
    ),
    stage(
      'clickhouse',
      'ClickHouse',
      clickhouse?.health,
      clickhouse?.health === 'failed' ? undefined : count(clickhouse?.writesPerSecond, '行/秒'),
      undefined,
    ),
  ]
  const visibleTone = summarize(stages.map((reading) => reading.tone)).tone
  if (pipeline !== undefined && summarize([visibleTone, STAGE_TONE[pipeline.health]]).tone !== visibleTone) {
    stages.push(stage('overview', '后端总览', pipeline.health, undefined, '请核对后端基础设施与任务协调状态'))
  }
  return [collectorReading(sources, nameOf), ...stages, coverageReading(sources)]
}

export interface HealthSummary {
  /** The worst tone among the services that are not fine; `ok` when all are. */
  tone: HealthTone
  /** Services that need a look or are broken. */
  troubled: number
  /** Services whose state cannot be told. */
  unknown: number
}

/** How the services stand together: broken outranks needing a look, which outranks unknown. */
export function summarize(tones: readonly HealthTone[]): HealthSummary {
  const troubled = tones.filter((tone) => tone === 'warning' || tone === 'critical').length
  const unknown = tones.filter((tone) => tone === 'unknown').length
  const tone: HealthTone = tones.includes('critical')
    ? 'critical'
    : tones.includes('warning')
      ? 'warning'
      : unknown > 0
        ? 'unknown'
        : 'ok'
  return { tone, troubled, unknown }
}
