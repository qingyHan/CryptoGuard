/**
 * The dashboard's answer to its question — is the system and the market trustworthy now, and is there
 * anything to handle first — from four criteria: the pipeline, data quality, the exchanges and the
 * alerts. A criterion whose read failed or never arrived is unknown, never assumed fine.
 */
import type { AlertStatistics } from '@/domains/alerts'
import {
  INCIDENT_STATE_TEXT,
  SOURCES_TONE,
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

const PIPELINE_STATE: Readonly<Record<PipelineOverview['health'], { tone: CriterionTone; state: string }>> = {
  ok: { tone: 'ok', state: '链路通畅' },
  starting: { tone: 'warning', state: '正在启动' },
  degraded: { tone: 'warning', state: '链路降级' },
  failed: { tone: 'critical', state: '链路故障' },
  unknown: { tone: 'unknown', state: '状态未知' },
}

function pipelineCriterion(pipeline: PipelineOverview | undefined): Criterion {
  const base = { id: 'pipeline', label: '数据链路' } as const
  if (pipeline === undefined) return { ...base, tone: 'unknown', state: '状态未知', figure: UNKNOWN_FIGURE }
  const rate = pipeline.kafka?.ratePerSecond
  const figure = rate === undefined ? '吞吐未知' : `${formatNumber(rate, 0)} 条/秒`
  return { ...base, ...PIPELINE_STATE[pipeline.health], figure }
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

function sourcesCriterion(sources: SourcesHealth | undefined): Criterion {
  const base = { id: 'sources', label: '行情源' } as const
  if (sources === undefined) return { ...base, tone: 'unknown', state: '状态未知', figure: UNKNOWN_FIGURE }
  const online = sources.connections.filter((connection) => connection.connected === true).length
  const figure =
    sources.connections.length === 0
      ? '连接未知'
      : `${String(online)} / ${String(sources.connections.length)} 个交易所在线`
  const tone = SOURCES_TONE[sources.status]
  if (sources.status === 'degraded') {
    const state =
      sources.degradedSymbols === undefined ? '覆盖不足' : `${String(sources.degradedSymbols)} 个交易对覆盖不足`
    return { ...base, tone, state, figure }
  }
  if (sources.status === 'healthy') return { ...base, tone, state: '覆盖充足', figure }
  return { ...base, tone, state: sources.status === 'starting' ? '正在启动' : '证据不可用', figure }
}

function alertsCriterion(statistics: AlertStatistics | undefined): Criterion {
  const base = { id: 'alerts', label: '待处理预警' } as const
  if (statistics === undefined) return { ...base, tone: 'unknown', state: '数量未知', figure: UNKNOWN_FIGURE }
  const figure = `严重 ${String(statistics.critical)}，高 ${String(statistics.high)}`
  if (statistics.critical > 0)
    return { ...base, tone: 'critical', state: `${String(statistics.open)} 条待处理`, figure }
  if (statistics.open > 0) return { ...base, tone: 'warning', state: `${String(statistics.open)} 条待处理`, figure }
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
  const { named, prefix } = SUBJECT[criterion.id]
  return criterion.state.includes(named) ? criterion.state : `${prefix}${criterion.state}`
}

export interface VerdictInput {
  pipeline: PipelineOverview | undefined
  incident: QualityIncident | undefined
  quality: QualitySnapshot | undefined
  sources: SourcesHealth | undefined
  statistics: AlertStatistics | undefined
}

export function verdictOf(input: VerdictInput): Verdict {
  const criteria = [
    pipelineCriterion(input.pipeline),
    qualityCriterion(input.incident, input.quality),
    sourcesCriterion(input.sources),
    alertsCriterion(input.statistics),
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
