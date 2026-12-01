/**
 * The reasons the DQ services write (`stable`, `quarantineBurst=12/20`,
 * `phase=OPEN,status=WATCH,sourceHealth=DEGRADED,coverage=0.3077,degradedSymbols=9,ack-pending`,
 * `activeMismatch expected=true,observed=false`) in words. A clause this page does not know is left as
 * the backend wrote it rather than dropped: an operator may still recognise it.
 */
import { exchangeName, reasonName, stateText } from './codes'

const WORDS: Readonly<Record<string, string>> = {
  stable: '稳定',
  'not-evaluated-yet': '等待评估',
  'ack-pending': '等待人工确认',
  'not-acknowledged': '未确认',
  'not-configured': '未配置',
  loadSheddingNotActive: '降载未生效',
  planAwaitingObservation: '计划已变化，等待本次执行核对',
  controlWriteAwaitingVerification: '操作后状态待核对，旧执行结果不代表本次操作',
  manualIntentMismatch: '人工意图与执行计划不一致，等待重新核对',
}

const percentText = (value: string): string | undefined => {
  const share = Number(value)
  return value.trim() !== '' && Number.isFinite(share) ? `${(share * 100).toFixed(1)}%` : undefined
}

/** `CODE:12` → [CODE, 12]. */
const counted = (value: string): [string, string] | undefined => {
  const at = value.lastIndexOf(':')
  return at <= 0 ? undefined : [value.slice(0, at), value.slice(at + 1)]
}

function clauseText(clause: string): string | undefined {
  const word = WORDS[clause]
  if (word !== undefined) return word
  const equals = clause.indexOf('=')
  if (equals <= 0) return undefined
  const key = clause.slice(0, equals)
  const value = clause.slice(equals + 1)
  switch (key) {
    case 'sourceHealth':
      return `源健康 ${stateText(value)}`
    case 'coverage': {
      const share = percentText(value)
      return share === undefined ? undefined : `覆盖率 ${share}`
    }
    case 'degradedSymbols':
      return `退化交易对 ${value} 个`
    case 'quarantineBurst':
      return `隔离激增 ${value}`
    case 'quarantineWarning':
      return `隔离预警 ${value}`
    case 'topReason': {
      const parts = counted(value)
      return parts === undefined ? undefined : `主要原因 ${reasonName(parts[0])}（${parts[1]} 次）`
    }
    case 'topExchange': {
      const parts = counted(value)
      return parts === undefined ? undefined : `主要交易所 ${exchangeName(parts[0])}（${parts[1]} 次）`
    }
    case 'primaryEvidence':
      return value === 'unavailable' ? '隔离明细暂不可读' : undefined
    case 'errorType':
      return `错误类型 ${value}`
    case 'suppressedSymbolStillActive':
      return `被抑制的 ${value} 仍在采集`
    default:
      return undefined
  }
}

/** The autonomy check's reasons put a name before their clauses: `actionMismatch expected=A,observed=B`. */
function headedText(head: string, rest: string): string | undefined {
  const fields = Object.fromEntries(
    rest.split(',').flatMap((clause) => {
      const equals = clause.indexOf('=')
      return equals <= 0 ? [] : [[clause.slice(0, equals).trim(), clause.slice(equals + 1).trim()]]
    }),
  )
  const expected = fields['expected'] ?? '—'
  const observed = fields['observed'] ?? '—'
  switch (head) {
    case 'activeMismatch':
      return `处置开关不一致（期望 ${expected}，实际 ${observed}）`
    case 'actionMismatch':
      return `处置动作不一致（期望 ${stateText(expected)}，实际 ${stateText(observed)}）`
    case 'exchangeMismatch':
      return `目标交易所不一致（期望 ${expected === '' ? '全局' : expected}，实际 ${observed === '' ? '全局' : observed}）`
    case 'exchangeStillActive':
      return `交易所仍在采集：${fields['activeSymbols'] ?? '—'}`
    default:
      return undefined
  }
}

/**
 * A reason in words; `fallback` when there is none. `phase=…,status=…` leads with the lifecycle and the
 * incident state (「待处理 / 观察」).
 */
export function reasonText(reason: string | undefined, fallback = '—'): string {
  const text = reason?.trim() ?? ''
  if (text === '') return fallback
  const space = text.indexOf(' ')
  if (space > 0) {
    const headed = headedText(text.slice(0, space), text.slice(space + 1))
    if (headed !== undefined) return headed
  }
  const clauses = text.split(',').map((clause) => clause.trim())
  const fields = new Map(
    clauses.flatMap((clause) => {
      const equals = clause.indexOf('=')
      return equals <= 0 ? [] : [[clause.slice(0, equals), clause.slice(equals + 1)] as const]
    }),
  )
  const phase = fields.get('phase')
  const lead = phase === undefined ? [] : [`${stateText(phase)} / ${stateText(fields.get('status'))}`]
  const rest = clauses
    .filter((clause) => !clause.startsWith('phase=') && !clause.startsWith('status='))
    .map((clause) => clauseText(clause) ?? clause)
  return [...lead, ...rest].join('，')
}
