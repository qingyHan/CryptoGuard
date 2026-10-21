/**
 * The analysis page's answer in four criteria — do the timeframes agree, does risk allow a trade, which
 * model is in force, and can the data be trusted — each in a sentence, each linking to where it is
 * shown in full. A criterion that was not read is unknown, never fine.
 */
import {
  CONFLUENCE_TEXT,
  DECISION_TEXT,
  GATE_TEXT,
  GOVERNANCE_TEXT,
  type Confluence,
  type GovernanceDecision,
  type RiskDecision,
} from '@/domains/analysis'
import {
  INCIDENT_STATE_TEXT,
  type HealthTone,
  type QualityIncident,
  type QualitySnapshot,
  type SourcesHealth,
} from '@/domains/monitor'
import { formatPercent } from '@/shared/lib/format'

export interface Criterion {
  id: 'confluence' | 'risk' | 'model' | 'data'
  label: string
  tone: HealthTone
  state: string
  figure: string
}

const AGREEING = new Set(['STRONG_CONFLUENCE', 'CONFLUENCE'])

function confluenceCriterion(confluence: Confluence | undefined): Criterion {
  const base = { id: 'confluence', label: '多周期' } as const
  if (confluence?.status === undefined) return { ...base, tone: 'unknown', state: '未读取', figure: '覆盖未知' }
  const coverage =
    confluence.available === undefined || confluence.expected === undefined
      ? '覆盖未知'
      : `覆盖 ${String(confluence.available)} / ${String(confluence.expected)} 个周期`
  return {
    ...base,
    tone: AGREEING.has(confluence.status) ? 'ok' : 'warning',
    state: CONFLUENCE_TEXT[confluence.status] ?? confluence.status,
    figure: coverage,
  }
}

function riskCriterion(risk: RiskDecision | undefined): Criterion {
  const base = { id: 'risk', label: '风控' } as const
  if (risk?.status === undefined) return { ...base, tone: 'unknown', state: '未读取', figure: '门禁未知' }
  const gate = risk.gate.status
  const tone: HealthTone =
    risk.status === 'BLOCKED' || gate === 'BLOCK'
      ? 'critical'
      : risk.status === 'WATCH_ONLY' || gate === 'WARN'
        ? 'warning'
        : risk.status === 'READY' && gate === 'PASS'
          ? 'ok'
          : 'unknown'
  return {
    ...base,
    tone,
    state: DECISION_TEXT[risk.status] ?? risk.status,
    figure: gate === undefined ? '门禁未报告' : `门禁 ${GATE_TEXT[gate]}`,
  }
}

const NEEDS_ATTENTION = new Set(['ROLLBACK_TO_CHAMPION', 'MANUAL_REVIEW'])

function modelCriterion(governance: GovernanceDecision | undefined): Criterion {
  const base = { id: 'model', label: '模型' } as const
  if (governance?.status === undefined) return { ...base, tone: 'unknown', state: '未读取', figure: '治理决策未知' }
  const figure = governance.selectedModel === undefined ? '在用模型未提供' : `在用 ${governance.selectedModel}`
  return {
    ...base,
    tone:
      governance.status === 'NO_OUTCOME_DATA' ? 'unknown' : NEEDS_ATTENTION.has(governance.status) ? 'warning' : 'ok',
    state: GOVERNANCE_TEXT[governance.status] ?? governance.status,
    figure,
  }
}

const SEVERITY: Readonly<Record<HealthTone, number>> = { ok: 0, unknown: 1, warning: 2, critical: 3 }

/** Data trust, read from the same quality and source readings as the status center. */
function dataCriterion(
  incident: QualityIncident | undefined,
  quality: QualitySnapshot | undefined,
  sources: SourcesHealth | undefined,
): Criterion {
  const base = { id: 'data', label: '数据可信度' } as const
  const qualityTone: HealthTone =
    incident === undefined
      ? 'unknown'
      : incident.state === 'pass'
        ? 'ok'
        : incident.state === 'watch'
          ? 'warning'
          : incident.state === 'alert'
            ? 'critical'
            : 'unknown'
  const sourcesTone: HealthTone =
    sources === undefined || sources.status === 'unknown' || sources.status === 'starting'
      ? 'unknown'
      : sources.status === 'healthy'
        ? 'ok'
        : 'warning'
  const tone = SEVERITY[qualityTone] >= SEVERITY[sourcesTone] ? qualityTone : sourcesTone
  const parts = [
    quality?.avgScore === undefined ? '质量分未知' : `质量分 ${formatPercent(quality.avgScore)}`,
    sources?.coverage === undefined ? '源覆盖未知' : `源覆盖 ${formatPercent(sources.coverage)}`,
  ]
  const state =
    tone === 'ok'
      ? '可信'
      : tone === 'unknown'
        ? '未知'
        : incident !== undefined && qualityTone === tone
          ? INCIDENT_STATE_TEXT[incident.state]
          : '行情源降级'
  return { ...base, tone, state, figure: parts.join(' · ') }
}

export interface ConclusionInput {
  confluence: Confluence | undefined
  risk: RiskDecision | undefined
  governance: GovernanceDecision | undefined
  incident: QualityIncident | undefined
  quality: QualitySnapshot | undefined
  sources: SourcesHealth | undefined
}

export function conclusionOf(input: ConclusionInput): readonly Criterion[] {
  return [
    confluenceCriterion(input.confluence),
    riskCriterion(input.risk),
    modelCriterion(input.governance),
    dataCriterion(input.incident, input.quality, input.sources),
  ]
}
