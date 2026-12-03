/**
 * Model governance (AnalysisAdvancedController, ModelGateMonitorService, ModelVersionRegistry): which
 * model is champion and which challenger, what the gate decided and why, the scorecards it decided on,
 * and the physical registry with its audit trail. The registry's transitions are the only writes:
 * approve a candidate, promote an approved artifact, roll back to a retired one — each allowed from one
 * status only, by ADMIN and OPS, and recorded under the server's own operator name.
 */
import {
  booleanIn,
  countIn,
  isRecord,
  momentIn,
  numberIn,
  percentShareIn,
  recordAt,
  recordsIn,
  textIn,
  textsIn,
  type Fields,
} from '@/shared/lib/fields'
import { governanceDecisionFrom, type GovernanceDecision } from './models'

interface ModelRole {
  role: string | undefined
  model: string | undefined
  version: string | undefined
  trainingWindow: string | undefined
  /** Share of traffic, 0–1. */
  traffic: number | undefined
  active: boolean | undefined
}

interface Gate {
  status: string | undefined
  action: string | undefined
  selectedModel: string | undefined
  recommendedModel: string | undefined
  recommendation: string | undefined
  switchAllowed: boolean | undefined
  sampleCount: number | undefined
  /** Share, 0–1. */
  hitRate: number | undefined
  avgAlignedReturnBps: number | undefined
  reasons: readonly string[]
  updatedAt: number | undefined
}

interface GateChange extends Gate {
  change: string | undefined
}

export interface RegistryEntry {
  role: string | undefined
  model: string
  version: string
  featureVersion: string | undefined
  trainingWindow: string | undefined
  status: string | undefined
  sha256: string | undefined
  registeredBy: string | undefined
  promotedAt: number | undefined
  updatedAt: number | undefined
}

interface RegistryAudit {
  at: number | undefined
  change: string | undefined
  model: string | undefined
  version: string | undefined
  status: string | undefined
  operator: string | undefined
  reason: string | undefined
}

type AuditHistoryStatus = 'AVAILABLE' | 'PARTIAL' | 'EMPTY' | 'UNAVAILABLE' | 'NOT_APPLICABLE' | 'UNREPORTED'

export interface Governance {
  recentHours: number | undefined
  ready: boolean | undefined
  evaluatedAt: number | undefined
  champion: ModelRole | undefined
  challenger: ModelRole | undefined
  /** Share of traffic the challenger gets, 0–1. */
  canaryRatio: number | undefined
  decision: GovernanceDecision & {
    challengerEligible: boolean | undefined
    switchAllowed: boolean | undefined
    automatedDecisionReady: boolean | undefined
  }
  gate: Gate
  registry: {
    reported: boolean
    /** The registry is backed by the database (otherwise the configuration stands in for it). */
    physical: boolean | undefined
    ready: boolean | undefined
    status: string | undefined
    reasons: readonly string[]
    entries: readonly RegistryEntry[]
    /** Newest first. */
    audits: readonly RegistryAudit[]
    auditStatus: AuditHistoryStatus
  }
  historyStatus: AuditHistoryStatus
  /** Newest first. */
  history: readonly GateChange[]
}

function roleOf(fields: Fields): ModelRole | undefined {
  if (Object.keys(fields).length === 0) return undefined
  return {
    role: textIn(fields, 'role'),
    model: textIn(fields, 'modelName'),
    version: textIn(fields, 'modelVersion'),
    trainingWindow: textIn(fields, 'trainingWindow'),
    traffic: numberIn(fields, 'trafficRatio'),
    active: booleanIn(fields, 'active'),
  }
}

/**
 * A gate snapshot; its hit rate is a percentage at the source. With no sample behind it (the backend's
 * empty snapshot, `NO_DATA`) its rates are written as 0 without measuring anything, so they are unknown.
 */
function gateOf(fields: Fields): Gate {
  const sampleCount = countIn(fields, 'sampleCount')
  const measured = sampleCount !== undefined && sampleCount > 0
  return {
    status: textIn(fields, 'gateStatus'),
    action: textIn(fields, 'gateAction'),
    selectedModel: textIn(fields, 'selectedModel'),
    recommendedModel: textIn(fields, 'recommendedModel'),
    recommendation: textIn(fields, 'recommendationStatus'),
    switchAllowed: booleanIn(fields, 'switchAllowed'),
    sampleCount,
    hitRate: measured ? percentShareIn(fields, 'hitRate') : undefined,
    avgAlignedReturnBps: measured ? numberIn(fields, 'avgAlignedReturnBps') : undefined,
    reasons: textsIn(fields, 'reasons'),
    updatedAt: momentIn(fields, 'updatedAt'),
  }
}

function entryOf(fields: Fields): RegistryEntry[] {
  const model = textIn(fields, 'modelName')
  const version = textIn(fields, 'modelVersion')
  if (model === undefined || version === undefined) return []
  return [
    {
      role: textIn(fields, 'role'),
      model,
      version,
      featureVersion: textIn(fields, 'featureVersion'),
      trainingWindow: textIn(fields, 'trainingWindow'),
      status: textIn(fields, 'status')?.toUpperCase(),
      sha256: textIn(fields, 'artifactSha256'),
      registeredBy: textIn(fields, 'registeredBy'),
      promotedAt: momentIn(fields, 'promotedAt'),
      updatedAt: momentIn(fields, 'updatedAt'),
    },
  ]
}

function auditOf(fields: Fields): RegistryAudit {
  return {
    at: momentIn(fields, 'createdAt'),
    change: textIn(fields, 'changeType'),
    model: textIn(fields, 'modelName'),
    version: textIn(fields, 'modelVersion'),
    status: textIn(fields, 'status'),
    operator: textIn(fields, 'operator'),
    reason: textIn(fields, 'reason'),
  }
}

const newestFirst = <T extends { at?: number | undefined; updatedAt?: number | undefined }>(rows: readonly T[]): T[] =>
  rows.toSorted((a, b) => (b.at ?? b.updatedAt ?? 0) - (a.at ?? a.updatedAt ?? 0))

const gateChangeOf = (row: Fields): GateChange => Object.assign(gateOf(row), { change: textIn(row, 'changeType') })

function auditStatusOf(status: string | undefined, rows: unknown): AuditHistoryStatus {
  switch (status) {
    case 'AVAILABLE':
    case 'PARTIAL':
      return Array.isArray(rows) && rows.some(isRecord) ? status : 'UNREPORTED'
    case 'EMPTY':
      return Array.isArray(rows) && rows.length === 0 ? status : 'UNREPORTED'
    case 'UNAVAILABLE':
    case 'NOT_APPLICABLE':
      return status
    case undefined:
    default:
      return 'UNREPORTED'
  }
}

/** GET /analysis/model/governance, whole. */
export function governanceFrom(data: unknown): Governance {
  if (!isRecord(data)) throw new TypeError('The governance response is not an object.')
  const governance = recordAt(data, 'governance')
  const decision = recordAt(governance, 'decision')
  const physical = recordAt(data, 'physicalRegistry')
  const readiness = recordAt(governance, 'registry')
  return {
    recentHours: countIn(data, 'recentHours') ?? countIn(governance, 'recentHours'),
    ready: booleanIn(governance, 'ready'),
    evaluatedAt: momentIn(governance, 'evaluatedAt'),
    champion: roleOf(recordAt(governance, 'champion')),
    challenger: roleOf(recordAt(governance, 'challenger')),
    canaryRatio: numberIn(governance, 'canaryRatio'),
    decision: {
      ...governanceDecisionFrom(data),
      challengerEligible: booleanIn(decision, 'challengerEligible'),
      switchAllowed: booleanIn(decision, 'switchAllowed'),
      automatedDecisionReady: booleanIn(decision, 'automatedDecisionReady'),
    },
    gate: gateOf(recordAt(governance, 'gate')),
    registry: {
      reported: isRecord(data['physicalRegistry']),
      physical: booleanIn(physical, 'physicalRegistryEnabled'),
      ready: booleanIn(physical, 'ready') ?? booleanIn(readiness, 'ready'),
      status: textIn(physical, 'status') ?? textIn(readiness, 'status'),
      reasons: [...textsIn(physical, 'reasons'), ...textsIn(readiness, 'reasons')],
      entries: recordsIn(physical, 'entries').flatMap(entryOf),
      audits: newestFirst(recordsIn(physical, 'audits').map(auditOf)),
      auditStatus: auditStatusOf(textIn(physical, 'auditStatus'), physical['audits']),
    },
    historyStatus: auditStatusOf(textIn(data, 'historyStatus'), data['history']),
    history: newestFirst(recordsIn(data, 'history').map(gateChangeOf)),
  }
}

export interface ScoreRow {
  model: string
  horizonMinutes: number | undefined
  sampleCount: number | undefined
  /** Share, 0–1. */
  hitRate: number | undefined
  avgAlignedReturnBps: number | undefined
  avgReturnBps: number | undefined
  /** Never negative. */
  avgMaeBps: number | undefined
  latestAt: number | undefined
  gate: string | undefined
}

export interface Scorecard {
  recommendation: { status: string | undefined; model: string | undefined; reason: string | undefined }
  /** The model in force. */
  active: readonly ScoreRow[]
  /** Every model compared. */
  compared: readonly ScoreRow[]
}

function scoreRowOf(fields: Fields): ScoreRow[] {
  const model = textIn(fields, 'model_name', 'modelName')
  if (model === undefined) return []
  const mae = numberIn(fields, 'avg_max_adverse_excursion_bps', 'avgMaxAdverseExcursionBps')
  return [
    {
      model,
      horizonMinutes: countIn(fields, 'horizon_minutes', 'horizonMinutes'),
      sampleCount: countIn(fields, 'sample_count', 'sampleCount'),
      hitRate: percentShareIn(fields, 'hit_rate', 'hitRate'),
      avgAlignedReturnBps: numberIn(fields, 'avg_aligned_return_bps', 'avgAlignedReturnBps'),
      avgReturnBps: numberIn(fields, 'avg_return_bps', 'avgReturnBps'),
      avgMaeBps: mae === undefined ? undefined : Math.max(0, mae),
      latestAt: momentIn(fields, 'latest_evaluated_at', 'latestEvaluatedAt', 'latest_signal_ts', 'latestSignalTs'),
      gate: textIn(fields, 'gate_status', 'gateStatus'),
    },
  ]
}

/** GET /analysis/model/scorecard. */
export function scorecardFrom(data: unknown): Scorecard {
  if (!isRecord(data)) throw new TypeError('The scorecard is not an object.')
  const recommendation = recordAt(data, 'recommendation')
  return {
    recommendation: {
      status: textIn(recommendation, 'status'),
      model: textIn(recommendation, 'recommendedModel'),
      reason: textIn(recommendation, 'reason'),
    },
    active: recordsIn(data, 'activeItems').flatMap(scoreRowOf),
    compared: recordsIn(data, 'items').flatMap(scoreRowOf),
  }
}

export type RegistryAction = 'approve' | 'promote' | 'rollback'

/** The one transition each status allows (ModelVersionRegistry); other statuses allow none. */
const ACTION_BY_STATUS: Readonly<Record<string, RegistryAction>> = {
  CANDIDATE: 'approve',
  APPROVED: 'promote',
  RETIRED: 'rollback',
}

export const registryActionOf = (entry: RegistryEntry): RegistryAction | undefined =>
  entry.status === undefined ? undefined : ACTION_BY_STATUS[entry.status]

export const REGISTRY_ACTION_TEXT: Readonly<Record<RegistryAction, string>> = {
  approve: '审批',
  promote: '晋升',
  rollback: '回滚',
}

/** What a transition does, said before it is confirmed. */
export const ACTION_CONSEQUENCE: Readonly<Record<RegistryAction, string>> = {
  approve: '把候选制品标为已审批；它仍不接流量，晋升后才生效。',
  promote: '让已审批的制品成为生效版本；同一角色当前生效的制品会被退役。',
  rollback: '让已退役的制品重新生效；同一角色当前生效的制品会被退役。',
}

/** The request body, as the backend reads it. */
export interface TransitionBody {
  role: string | undefined
  modelName: string
  modelVersion: string
  reason: string
}

export interface TransitionResult {
  action: string | undefined
  target: RegistryEntry | undefined
  retired: readonly RegistryEntry[]
  reason: string | undefined
  /** The operator the server recorded (its own user context, not anything the client sent). */
  operator: string | undefined
  changedAt: number | undefined
}

/** POST /analysis/model/registry/{approve|promote|rollback}. */
export function transitionResultFrom(data: unknown): TransitionResult {
  if (!isRecord(data)) throw new TypeError('The registry transition answered nothing readable.')
  return {
    action: textIn(data, 'action'),
    target: entryOf(recordAt(data, 'target'))[0],
    retired: recordsIn(data, 'retiredEntries').flatMap(entryOf),
    reason: textIn(data, 'reason'),
    operator: textIn(data, 'operator'),
    changedAt: momentIn(data, 'changedAt'),
  }
}

export const GATE_STATUS_TEXT: Readonly<Record<string, string>> = {
  CANARY_PROMOTED: '挑战者已晋升',
  CANARY_OBSERVE: '观察挑战者',
  CANARY_BLOCKED: '挑战者被阻断',
  MANUAL_REVIEW: '需人工复核',
  FOLLOW_RECOMMENDATION: '跟随推荐',
  BASELINE_LOCKED: '锁定基线',
  NO_DATA: '暂无数据',
}

export const RECOMMENDATION_TEXT: Readonly<Record<string, string>> = {
  PROMOTE_CANARY: '建议晋升挑战者',
  OBSERVE_CANARY: '继续观察挑战者',
  KEEP_BASELINE: '保持基线',
  OBSERVE_BEST: '观察表现最好的模型',
  KEEP_CURRENT: '保持当前模型',
  NO_DATA: '暂无数据',
}

export type GateTone = 'ok' | 'warning' | 'critical' | 'neutral'

/** A blocked challenger is a danger; review and observation are warnings. */
export const GATE_TONE: Readonly<Record<string, GateTone>> = {
  CANARY_PROMOTED: 'ok',
  CANARY_OBSERVE: 'warning',
  MANUAL_REVIEW: 'warning',
  CANARY_BLOCKED: 'critical',
}

/** The governance windows the page offers, in hours (the backend keeps it within 24–720). */
export const GOVERNANCE_WINDOWS = [24, 72, 168, 720] as const
