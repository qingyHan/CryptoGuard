/**
 * The dashboard's answer to its question — is the system and the market trustworthy now, and is there
 * anything to handle first — from four criteria: the pipeline, data quality, the exchanges and the
 * alerts. A criterion whose read failed or never arrived is unknown, never assumed fine. The pipeline
 * and the exchanges are judged from the same service readings as the shell's status center, so the two
 * never disagree about the same answer.
 */
import type { AlertBacklog } from '@/domains/alerts'
import { exchangeOf } from '@/domains/market'
import {
  INCIDENT_STATE_TEXT,
  connectionStateOf,
  serviceReadings,
  summarize,
  type HealthTone,
  type PipelineOverview,
  type QualityIncident,
  type QualitySnapshot,
  type SourcesHealth,
} from '@/domains/monitor'
import { formatNumber, formatPercent } from '@/shared/lib/format'

export type CriterionTone = HealthTone

export interface Criterion {
  id: 'pipeline' | 'quality' | 'sources' | 'alerts'
  label: string
  tone: CriterionTone
  /** The criterion's state in a few words. */
  state: string
  /** The figure behind it. */
  figure: string
}

export interface Verdict {
  tone: CriterionTone
  headline: string
  /** The criteria that are not fine, as one sentence; empty when all are fine. */
  detail: string
  criteria: readonly Criterion[]
}

const UNKNOWN_FIGURE = '暂无读数'

type Readings = ReturnType<typeof serviceReadings>

/**
 * The pipeline as the collector, Kafka, Flink and ClickHouse stand together: the worst of them, and the
 * ones that are not fine by name.
 */
function pipelineCriterion(readings: Readings, pipeline: PipelineOverview | undefined): Criterion {
  const base = { id: 'pipeline', label: '数据链路' } as const
  const stages = readings.filter((reading) => reading.id !== 'coverage')
  const { tone } = summarize(stages.map((reading) => reading.tone))
  const rate = pipeline?.kafka?.ratePerSecond
  const figure =
    pipeline === undefined ? UNKNOWN_FIGURE : rate === undefined ? '吞吐未知' : `${formatNumber(rate, 0)} 条/秒`
  if (tone === 'ok') return { ...base, tone, state: '链路通畅', figure }
  if (tone === 'unknown') return { ...base, tone, state: '状态未知', figure }
  const troubled = stages.filter((reading) => reading.tone === 'warning' || reading.tone === 'critical')
  return { ...base, tone, state: troubled.map((reading) => `${reading.label} ${reading.state}`).join('、'), figure }
}

function qualityCriterion(incident: QualityIncident | undefined, quality: QualitySnapshot | undefined): Criterion {
  const base = { id: 'quality', label: '数据质量' } as const
  const score = quality?.avgScore
  const figure = score === undefined ? '质量分未知' : `质量分 ${formatPercent(score)}`
  if (incident === undefined) return { ...base, tone: 'unknown', state: '状态未知', figure }
  const tone: CriterionTone =
    incident.state === 'pass'
      ? 'ok'
      : incident.state === 'watch'
        ? 'warning'
        : incident.state === 'alert'
          ? 'critical'
          : 'unknown'
  return { ...base, tone, state: INCIDENT_STATE_TEXT[incident.state], figure }
}

/** The exchanges' coverage, read as the status center reads it. */
function sourcesCriterion(readings: Readings, sources: SourcesHealth | undefined): Criterion {
  const base = { id: 'sources', label: '行情源' } as const
  const coverage = readings.find((reading) => reading.id === 'coverage')
  const online = sources?.connections.filter((connection) => connection.connected === true).length
  const figure =
    sources === undefined ||
    sources.connections.length === 0 ||
    sources.status === 'unknown' ||
    sources.connections.some((connection) => connectionStateOf(connection, sources) === 'unknown')
      ? UNKNOWN_FIGURE
      : `${String(online ?? 0)} / ${String(sources.connections.length)} 个交易所在线`
  if (coverage === undefined) return { ...base, tone: 'unknown', state: '状态未知', figure }
  const state =
    sources?.status === 'degraded' && sources.degradedSymbols !== undefined
      ? `${String(sources.degradedSymbols)} 个交易对覆盖不足`
      : coverage.state
  return { ...base, tone: coverage.tone, state, figure }
}

function alertsCriterion(backlog: AlertBacklog | undefined): Criterion {
  const base = { id: 'alerts', label: '待处理预警' } as const
  if (backlog === undefined) return { ...base, tone: 'unknown', state: '数量未知', figure: UNKNOWN_FIGURE }
  const figure = `严重 ${String(backlog.critical)}，高 ${String(backlog.high)}`
  if (backlog.critical > 0) return { ...base, tone: 'critical', state: `${String(backlog.open)} 条待处理`, figure }
  if (backlog.open > 0) return { ...base, tone: 'warning', state: `${String(backlog.open)} 条待处理`, figure }
  return { ...base, tone: 'ok', state: '没有待处理', figure }
}

/** How each criterion's state names its subject, and the subject to add when it does not. */
const SUBJECT: Readonly<Record<Exclude<Criterion['id'], 'alerts'>, { named: string; prefix: string }>> = {
  pipeline: { named: '链路', prefix: '数据链路' },
  quality: { named: '质量', prefix: '数据质量' },
  sources: { named: '交易对', prefix: '行情源' },
}

/** A criterion as a clause of the verdict's sentence, naming its subject once. */
function summaryOf(criterion: Criterion): string {
  if (criterion.id === 'alerts') {
    return criterion.tone === 'unknown' ? '预警数量未知' : criterion.state.replace('条待处理', '条预警待处理')
  }
  // Stages that are not fine are named: "数据链路中 Flink 降级".
  if (criterion.id === 'pipeline' && (criterion.tone === 'warning' || criterion.tone === 'critical')) {
    return `数据链路中 ${criterion.state}`
  }
  const { named, prefix } = SUBJECT[criterion.id]
  return criterion.state.includes(named) ? criterion.state : `${prefix}${criterion.state}`
}

export interface VerdictInput {
  pipeline: PipelineOverview | undefined
  incident: QualityIncident | undefined
  quality: QualitySnapshot | undefined
  sources: SourcesHealth | undefined
  backlog: AlertBacklog | undefined
}

export function verdictOf(input: VerdictInput): Verdict {
  const readings = serviceReadings(input.pipeline, input.sources, (name) => exchangeOf(name).label)
  const criteria = [
    pipelineCriterion(readings, input.pipeline),
    qualityCriterion(input.incident, input.quality),
    sourcesCriterion(readings, input.sources),
    alertsCriterion(input.backlog),
  ]
  const worrying = criteria.filter((criterion) => criterion.tone === 'warning' || criterion.tone === 'critical')
  const unknown = criteria.filter((criterion) => criterion.tone === 'unknown')
  const detail = [...worrying, ...unknown].map(summaryOf).join('，')
  if (criteria.some((criterion) => criterion.tone === 'critical')) {
    return { tone: 'critical', headline: '有问题需要立即处理', detail, criteria }
  }
  if (worrying.length > 0) {
    return { tone: 'warning', headline: `有 ${String(worrying.length)} 项需要关注`, detail, criteria }
  }
  if (unknown.length > 0) return { tone: 'unknown', headline: '部分状态无法确认', detail, criteria }
  return { tone: 'ok', headline: '一切正常', detail: '', criteria }
}
