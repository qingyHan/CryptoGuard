/**
 * Data quality: the current scores, their trend, the incident the backend keeps open while quality is
 * at risk, and the automatic remediation in force. Values the backend does not give stay undefined and
 * are shown as unknown; nothing defaults to a reassuring value.
 */

export interface QualitySnapshot {
  /** Average quality score, 0–1. */
  avgScore: number | undefined
  missingRate: number | undefined
  outlierRate: number | undefined
  coverage: number | undefined
  at: number | undefined
}

/** One point of a trend, oldest first in a series. */
export interface TrendPoint {
  at: number
  value: number
}

/**
 * - pass: quality is stable.
 * - watch: quality is at risk; the backend is watching.
 * - alert: quality is failing.
 * - starting: not evaluated yet.
 * - unknown: anything else.
 */
export type IncidentState = 'pass' | 'watch' | 'alert' | 'starting' | 'unknown'

export interface QualityIncident {
  state: IncidentState
  severity: string | undefined
  /** The DQ incident phase. The server reports outstanding operator action separately. */
  lifecycle: 'open' | 'mitigating' | 'recovering' | 'acknowledged' | 'closed' | 'unknown'
  operatorActionRequired: boolean | undefined
  /** Why, in the backend's terms; `explainReason` turns one into words. */
  reasons: readonly string[]
  /** Events quarantined in the incident window. */
  quarantined: number | undefined
  at: number | undefined
}

import type { DqRemediation } from '@/domains/dq/model'

export interface Remediation extends DqRemediation {
  /** Diagnostic observations, distinct from execution targets. */
  impactedSymbols: readonly { symbol: string; rejectedCount: number | undefined }[]
}

export function incidentStateOf(status: string | undefined): IncidentState {
  switch (status?.toUpperCase() ?? '') {
    case 'PASS':
      return 'pass'
    case 'WATCH':
      return 'watch'
    case 'ALERT':
      return 'alert'
    case 'STARTING':
      return 'starting'
    default:
      return 'unknown'
  }
}

export function lifecycleOf(status: string | undefined): QualityIncident['lifecycle'] {
  switch (status?.toUpperCase() ?? '') {
    case 'OPEN':
      return 'open'
    case 'MITIGATING':
      return 'mitigating'
    case 'RECOVERING':
      return 'recovering'
    case 'ACKED':
    case 'ACKNOWLEDGED':
      return 'acknowledged'
    case 'CLOSED':
    case 'RESOLVED':
      return 'closed'
    default:
      return 'unknown'
  }
}

export const INCIDENT_STATE_TEXT: Readonly<Record<IncidentState, string>> = {
  pass: '质量稳定',
  watch: '观察中',
  alert: '质量告警',
  starting: '尚未评估',
  unknown: '状态待确认',
}

export const REMEDIATION_ACTION_TEXT: Readonly<Record<string, string>> = {
  NONE: '未触发',
  AUTO: '自动处置',
  THROTTLE: '限流',
  QUARANTINE: '隔离',
  LOAD_SHEDDING: '降载',
  PAUSE_SOURCE: '暂停数据源',
  SUPPRESS_SYMBOLS: '抑制交易对',
  REDUCE_LOAD: '全局降载',
  PAUSE_EXCHANGE: '整所暂停',
  REDUCE_LOAD_AND_SUPPRESS_SYMBOLS: '降载并抑制',
  PAUSE_EXCHANGE_AND_REDUCE_LOAD: '暂停并降载',
}

const SOURCE_STATE_TEXT: Readonly<Record<string, string>> = {
  HEALTHY: '正常',
  DEGRADED: '降级',
  STARTING: '启动中',
  UNKNOWN: '状态未知',
}

const percent = (value: string): string | undefined => {
  const number = Number(value)
  return Number.isFinite(number) ? `${(number * 100).toFixed(1)}%` : undefined
}

/** Words for one `key=value` clause; undefined for a clause that means nothing to the reader. */
function clauseText(key: string, value: string): string | undefined {
  switch (key) {
    case 'sourceHealth':
      return `行情源${SOURCE_STATE_TEXT[value.toUpperCase()] ?? '状态未知'}`
    case 'coverage': {
      const share = percent(value)
      return share === undefined ? undefined : `覆盖率 ${share}`
    }
    case 'degradedSymbols':
      return /^\d+$/.test(value) ? `${value} 个交易对降级` : undefined
    case 'primaryEvidence':
      return value === 'unavailable' ? '核心证据不可用' : '核心证据状态异常'
    default:
      return undefined
  }
}

/**
 * A reason as the backend writes it (`stable`, `ack-pending`, `sourceHealth=DEGRADED,coverage=0.31`)
 * in words. Field names never reach the page: a clause it does not know is left out, and a reason it
 * cannot read at all says so.
 */
export function explainReason(reason: string): string {
  switch (reason.trim()) {
    case '':
      return '未说明原因'
    case 'stable':
      return '稳定'
    case 'not-evaluated-yet':
      return '等待评估'
    case 'ack-pending':
      return '等待人工确认'
    default:
      break
  }
  const words = reason
    .split(',')
    .map((clause) => clause.trim())
    .flatMap((clause) => {
      if (clause === 'ack-pending') return ['等待人工确认']
      const [key = '', value = ''] = clause.split('=', 2)
      const text = clauseText(key, value)
      return text === undefined ? [] : [text]
    })
  return words.length === 0 ? '原因暂无法解读' : words.join('，')
}
