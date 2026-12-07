/**
 * The words of the data-quality workbench: why the pipeline quarantined a trade (the backend's stable
 * `DqReasonCode`, common module), what each state the backend reports means, and where an audit entry
 * came from. The backend's own names stay on screen next to the words, so an operator can match a row
 * with logs and alerts.
 */

interface ReasonCode {
  code: string
  name: string
  /** What the check found, for the row's detail. */
  meaning: string
}

/** Every reason the pipeline quarantines for (`DqReasonCode`, in its order). */
export const REASON_CODES: readonly ReasonCode[] = [
  { code: 'CLOCK_SKEW', name: '时钟偏差', meaning: '成交时间与采集时间相差超过阈值，交易所时钟或网络可能异常。' },
  { code: 'LATENCY_SPIKE', name: '延迟突增', meaning: '从成交到采集的延迟超过阈值。' },
  { code: 'SEQ_GAP', name: '序列缺口', meaning: '成交序号不连续，可能漏收了成交。' },
  { code: 'LOW_DQ_SCORE', name: '质量分过低', meaning: '综合质量分低于隔离阈值。' },
  { code: 'INVALID_SYMBOL', name: '交易对无效', meaning: '交易对缺失或无法规范化。' },
  { code: 'INVALID_SOURCE_IDENTITY', name: '来源标识无效', meaning: '交易所或原始交易对缺失，无法确认数据来源。' },
  { code: 'INVALID_PRICE', name: '价格无效', meaning: '价格缺失、非正数或无法解析。' },
  { code: 'INVALID_QUANTITY', name: '数量无效', meaning: '数量缺失、非正数或无法解析。' },
  { code: 'INVALID_EVENT_TIME', name: '事件时间无效', meaning: '事件时间缺失或超出合理范围。' },
  { code: 'INVALID_TRADE_TIME', name: '成交时间无效', meaning: '成交时间缺失或超出合理范围。' },
  { code: 'INVALID_LATENCY', name: '延迟值无效', meaning: '延迟为负数或无法解析。' },
  { code: 'INVALID_DQ_SCORE', name: '质量分无效', meaning: '质量分不在 0 到 1 之间。' },
  { code: 'INVALID_DECIMAL_RANGE', name: '数值越界', meaning: '价格或数量超出可存储的范围。' },
  { code: 'INVALID_DECIMAL_SCALE', name: '小数位越界', meaning: '价格或数量的小数位超出可存储的精度。' },
]

const BY_CODE = new Map(REASON_CODES.map((reason) => [reason.code, reason]))

/** The backend reads `seq-gap` and `seq_gap` as `SEQ_GAP`; so does the page. */
export const reasonCodeOf = (text: string): string => text.trim().replace(/-/g, '_').toUpperCase()

/** A reason's name, or its code when the backend sends one this page does not know. */
export const reasonName = (code: string): string => BY_CODE.get(reasonCodeOf(code))?.name ?? code

export const reasonMeaning = (code: string): string | undefined => BY_CODE.get(reasonCodeOf(code))?.meaning

/** The exchanges the collector reads, as the quarantine table writes them (lower case). */
export const EXCHANGES = [
  { value: 'binance', label: 'Binance' },
  { value: 'okx', label: 'OKX' },
  { value: 'bybit', label: 'Bybit' },
] as const

export const exchangeName = (exchange: string): string =>
  EXCHANGES.find((each) => each.value === exchange.toLowerCase())?.label ?? exchange

/** The states the backend's DQ services report, in words; an unknown one is shown as written. */
const STATE_TEXT: Readonly<Record<string, string>> = {
  STARTING: '启动中',
  HEALTHY: '健康',
  DEGRADED: '退化',
  CRITICAL: '严重',
  WATCH: '观察',
  ALERT: '告警',
  PASS: '通过',
  FAIL: '失败',
  OPEN: '待处理',
  MITIGATING: '处置中',
  RECOVERING: '恢复中',
  CLOSED: '已关闭',
  ACKNOWLEDGED: '已确认',
  RESOLVED: '已解除',
  ESCALATED: '已升级',
  NONE: '无',
  AUTO: '自动',
  UNKNOWN: '未知',
  PENDING: '等待中',
  COMPLIANT: '已合规',
  NON_COMPLIANT: '未合规',
  THROTTLE: '限流',
  QUARANTINE: '隔离',
  WARN: '告警',
  SUPPRESS: '抑制',
  SUPPRESS_SYMBOLS: '抑制交易对',
  REDUCE_LOAD: '全局降载',
  PAUSE_EXCHANGE: '整所暂停',
  REDUCE_LOAD_AND_SUPPRESS_SYMBOLS: '降载并抑制',
  PAUSE_EXCHANGE_AND_REDUCE_LOAD: '暂停并降载',
  ACTIVE: '生效中',
  EXCHANGE: '整所',
  SYMBOL: '按交易对',
  GLOBAL: '全局',
  MULTIPLE: '多项措施',
  LEADER: '主节点',
  FOLLOWER: '从节点',
}

/** `WATCH` → 「观察」; empty → 「—」; a state this page does not know is shown as the backend wrote it. */
export function stateText(state: string | undefined): string {
  if (state === undefined || state.trim() === '') return '—'
  return STATE_TEXT[state.trim().toUpperCase()] ?? state
}

/** Where an audit entry came from (`triggerType`). */
const TRIGGER_TEXT: Readonly<Record<string, string>> = {
  SCHEDULED_REFRESH: '定时刷新',
  MANUAL_OVERRIDE_APPLIED: '人工接管',
  MANUAL_OVERRIDE_RELEASED: '释放接管',
  INCIDENT_ACKNOWLEDGED: '事件确认',
}

export function triggerText(trigger: string | undefined): string {
  if (trigger === undefined || trigger.trim() === '') return '—'
  return TRIGGER_TEXT[trigger.trim().toUpperCase()] ?? trigger
}
