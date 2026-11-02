/**
 * The Why engine's report on one alert (backend `WhyResponse`): a narrative citing evidence nodes, the
 * reasons for and against, similar past cases, and the evidence graph itself, with how each evidence
 * channel was collected. The rules here decide what each piece of evidence may be said to show — its
 * business time, the market moment it points to, a case's similarity and outcome, a model's signal —
 * and never put a value the evidence does not carry in its place (no default model, no 0 ms latency,
 * no 50 % confidence, no creation time standing in for a business time).
 */
import { normalizeSymbol } from '@/domains/market/model'
import { formatSigned } from '@/shared/lib/format'

export type Provenance = 'OBSERVED' | 'DERIVED' | 'SYNTHETIC' | 'UNKNOWN'

export interface EvidenceNode {
  nodeId: string
  /** `KLINE_SNAPSHOT`, `MODEL_PREDICTION`, … as the backend names it. */
  nodeType: string
  /** The evidence itself, read from the backend's JSON text; undefined when it could not be read. */
  payload: unknown
  readable: boolean
  /** How much the engine leaned on it, 0–1; undefined when not given. */
  relevance: number | undefined
  provenance: Provenance
}

export interface WhyClaim {
  claim: string
  evidenceIds: readonly string[]
  confidence: number | undefined
}

export interface WhyAnalogy {
  caseId: string
  /** 1 / (1 + L2 distance), 0–1; not a win rate. */
  similarity: number | undefined
  outcome: CaseOutcome
}

export interface WhyReport {
  summary: string
  drivers: readonly WhyClaim[]
  counterEvidence: readonly WhyClaim[]
  analogies: readonly WhyAnalogy[]
  nodes: readonly EvidenceNode[]
  /** Per evidence channel; a channel the backend did not report is absent. */
  collection: Readonly<Record<string, string>>
  model: string | undefined
  executionPath: string | undefined
  degradedReason: string | undefined
  /** Only when the engine itself ran: the deterministic fallback reports 0 without measuring. */
  latencyMs: number | undefined
  tokensIn: number | undefined
  tokensOut: number | undefined
  correlationId: string | undefined
}

/** The eight evidence channels the engine collects, in the order they are shown. */
export const EVIDENCE_CHANNELS = [
  'KLINE_SNAPSHOT',
  'ORDERBOOK_SNAPSHOT',
  'TRADE_BURST',
  'ON_CHAIN_EVENT',
  'FEATURE',
  'CASE_HISTORY',
  'MODEL_PREDICTION',
  'PRICE_ANOMALY',
] as const

const NODE_TYPE_TEXT: Readonly<Record<string, string>> = {
  MARKET_EVENT: '突发预警',
  KLINE_SNAPSHOT: 'K 线快照',
  ORDERBOOK_SNAPSHOT: '盘口深度',
  TRADE_BURST: '成交脉冲',
  ON_CHAIN_EVENT: '巨鲸链上',
  MACRO_CLOCK: '宏观时钟',
  FEATURE: '量化特征',
  CASE_HISTORY: '相似案例',
  MODEL_PREDICTION: '模型预测',
  PRICE_ANOMALY: '价格异常',
}

export const nodeTypeText = (type: string): string => NODE_TYPE_TEXT[type] ?? type

const COLLECTION_TEXT: Readonly<Record<string, string>> = {
  RETURNED: '已返回数据（待核验）',
  EMPTY: '查询完成，无匹配数据',
  UNAVAILABLE: '来源不可用',
  TIMEOUT: '查询超时',
  BUSY: '查询资源繁忙',
}

export const collectionText = (status: string | undefined): string =>
  (status === undefined ? undefined : COLLECTION_TEXT[status]) ?? '收集状态未知'

/** How collection went overall: channels that failed or did not report count against it. */
export function collectionSummary(collection: Readonly<Record<string, string>>): { missing: number; text: string } {
  const missing = EVIDENCE_CHANNELS.filter((channel) => {
    const status = collection[channel]
    return status !== 'RETURNED' && status !== 'EMPTY'
  }).length
  return { missing, text: missing > 0 ? `证据收集：${String(missing)} 路不可用或状态未知` : '证据收集：查询已完成' }
}

/** A part of the narrative: plain text, or a citation of an evidence node (known or not). */
export type NarrativePart = { kind: 'text'; text: string } | { kind: 'cite'; nodeId: string; known: boolean }

/**
 * The narrative split at its citations. A citation is `[id]` with any characters but whitespace and
 * brackets, so ids such as `brief:alert-1:0:query_alerts` are cited too.
 */
export function narrativeOf(summary: string, nodeIds: ReadonlySet<string>): NarrativePart[] {
  return summary
    .split(/(\[[^\s[\]]+\])/)
    .filter((piece) => piece !== '')
    .map((piece): NarrativePart => {
      const cited = /^\[([^\s[\]]+)\]$/.exec(piece)?.[1]
      return cited === undefined
        ? { kind: 'text', text: piece }
        : { kind: 'cite', nodeId: cited, known: nodeIds.has(cited) }
    })
}

type Fields = Readonly<Record<string, unknown>>
const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)
const recordsOf = (payload: unknown): Fields[] =>
  (Array.isArray(payload) ? payload : [payload]).filter((item): item is Fields => isRecord(item))

const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined

const numberOf = (value: unknown): number | undefined => {
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : undefined
}

/**
 * A moment as the backend writes it: epoch milliseconds (or seconds), ISO text, or zone-less text,
 * which is UTC (`2026-10-21 03:38:00`).
 */
export function momentOf(value: unknown): number | undefined {
  if (typeof value === 'number') {
    if (!Number.isFinite(value) || value <= 0) return undefined
    return value < 1e12 ? value * 1000 : value
  }
  const text = textOf(value)
  if (text === undefined) return undefined
  const iso = text.replace(' ', 'T')
  const parsed = Date.parse(/(?:Z|[+-]\d\d:?\d\d)$/i.test(iso) ? iso : `${iso}Z`)
  return Number.isNaN(parsed) ? undefined : parsed
}

/** Which field holds the business time of each kind of evidence, and what that time means. */
const TIME_FIELDS: Readonly<Record<string, { field: string; label: string; range: boolean }>> = {
  MARKET_EVENT: { field: 'triggerTime', label: '事件时间', range: false },
  CASE_HISTORY: { field: 'trigger_time', label: '历史案例触发时间', range: false },
  MODEL_PREDICTION: { field: 'ts', label: '模型记录时间', range: false },
  FEATURE: { field: 'ts', label: '特征时间', range: false },
  ORDERBOOK_SNAPSHOT: { field: 'observedAt', label: '盘口观测时间', range: false },
  KLINE_SNAPSHOT: { field: 'openTime', label: 'K 线开盘时间', range: true },
  TRADE_BURST: { field: 'T', label: '成交时间', range: true },
  ON_CHAIN_EVENT: { field: 'blockTime', label: '区块时间', range: true },
  PRICE_ANOMALY: { field: 'timestamp', label: '异常事件时间', range: true },
}

export interface BusinessTime {
  label: string
  start: number
  /** The latest moment, for evidence that spans a window. */
  end: number
}

/**
 * When the evidence happened in the market. A set of records needs a time on every one of them; the
 * time the node was created or queried never stands in for it.
 */
export function businessTimeOf(node: EvidenceNode): BusinessTime | undefined {
  const rule = TIME_FIELDS[node.nodeType]
  if (rule === undefined || !node.readable) return undefined
  const records = recordsOf(node.payload)
  if (records.length === 0) return undefined
  const moments = records.map((record) => momentOf(record[rule.field]))
  if (moments.some((moment) => moment === undefined)) return undefined
  const known = moments.filter((moment): moment is number => moment !== undefined)
  return { label: rule.label, start: Math.min(...known), end: Math.max(...known) }
}

export interface MarketLocation {
  symbol: string
  at: number
}

/**
 * Where on the market chart a piece of evidence points: its own pair and business time. A case from the
 * past never borrows the alert's pair; records naming different pairs point nowhere.
 */
export function marketLocationOf(node: EvidenceNode, alertSymbol: string | undefined): MarketLocation | undefined {
  const time = businessTimeOf(node)
  if (time === undefined) return undefined
  const named = recordsOf(node.payload).map((record) => {
    const raw = textOf(record['symbol']) ?? textOf(record['s']) ?? textOf(record['stdSymbol'])
    return raw === undefined ? undefined : normalizeSymbol(raw)
  })
  const pairs = new Set(named.filter((pair): pair is string => pair !== undefined))
  if (pairs.size > 1) return undefined
  const [own] = [...pairs]
  const symbol = own ?? (node.nodeType === 'CASE_HISTORY' ? undefined : alertSymbol)
  return symbol === undefined ? undefined : { symbol, at: time.start }
}

/** A case's similarity to this alert as the payload gives it: 0–1, or unknown. */
export function caseSimilarityOf(payload: unknown): number | undefined {
  const value = isRecord(payload) ? numberOf(payload['similarity']) : undefined
  return value !== undefined && value >= 0 && value <= 1 ? value : undefined
}

export type CaseOutcome =
  { kind: 'value'; ratio: number } | { kind: 'pending' } | { kind: 'unavailable' } | { kind: 'missing' }

/**
 * How a past case went 30 minutes later, as a ratio (0.02 is +2 %). A case still waiting for its window
 * is pending; an unreadable or impossible value (below −100 %) is missing, never zero.
 */
export function caseOutcomeOf(fields: Fields): CaseOutcome {
  const status = (
    textOf(fields['outcomeStatus']) ??
    textOf(fields['outcome_status']) ??
    textOf(fields['status'])
  )?.toUpperCase()
  if (status === 'WAITING_DATA' || status === 'PENDING') return { kind: 'pending' }
  if (status === 'UNAVAILABLE' || status === 'FAILED') return { kind: 'unavailable' }
  const raw =
    'post_return_30m' in fields
      ? fields['post_return_30m']
      : status === 'MATURED'
        ? (fields['postOutcomePct'] ?? fields['post_outcome_pct'])
        : undefined
  const ratio = typeof raw === 'number' && Number.isFinite(raw) && raw >= -1 ? raw : undefined
  return ratio === undefined ? { kind: 'missing' } : { kind: 'value', ratio }
}

const OUTCOME_TEXT: Readonly<Record<Exclude<CaseOutcome['kind'], 'value'>, string>> = {
  pending: '待结算',
  unavailable: '不可用',
  missing: '结果缺失',
}

export const caseOutcomeText = (outcome: CaseOutcome): string =>
  outcome.kind === 'value' ? `${formatSigned(outcome.ratio * 100, 2)}%` : OUTCOME_TEXT[outcome.kind]

export interface ModelPrediction {
  model: string
  direction: string
  /** 0–1 to six decimals, or a dash. */
  score: string
  semantics: string
  at: number | undefined
  version: string
}

const DIRECTIONS: Readonly<Record<string, string>> = { BUY: '看涨', SELL: '看跌', HOLD: '观望' }

/** A model's recorded signal, read by the backend's own contract; old fields are not promoted to facts. */
export function modelPredictionOf(payload: unknown): ModelPrediction {
  const fields = isRecord(payload) ? payload : {}
  const signal = textOf(fields['signal'])?.toUpperCase()
  const score = numberOf(fields['score'])
  return {
    model: textOf(fields['model_name']) ?? textOf(fields['modelName']) ?? '模型身份未提供',
    direction: (signal === undefined ? undefined : DIRECTIONS[signal]) ?? '方向未知',
    score: score !== undefined && score >= 0 && score <= 1 ? score.toFixed(6) : '—',
    semantics:
      fields['score_semantics'] === 'uncalibrated_direction_score'
        ? '未校准方向分数，不是胜率'
        : '分数语义未声明，不解释为概率',
    at: momentOf(fields['ts']),
    version: textOf(fields['model_version']) ?? '未提供',
  }
}

/** A one-line account of a piece of evidence, for the timeline. */
export function evidenceLineOf(node: EvidenceNode): string {
  if (!node.readable) return '载荷数据解析错误'
  const records = recordsOf(node.payload)
  const first = records[0] ?? {}
  switch (node.nodeType) {
    case 'MARKET_EVENT':
      return `市场事件：${textOf(first['message']) ?? '检测到异动'}`
    case 'KLINE_SNAPSHOT': {
      const closes = records
        .map((record) => numberOf(record['close']))
        .filter((close): close is number => close !== undefined)
      if (closes.length === 0) return 'K 线：样本缺少收盘价'
      const low = Math.min(...closes)
      const high = Math.max(...closes)
      const swing = low > 0 ? ((high - low) / low) * 100 : undefined
      return `K 线价格区间浮动：${swing === undefined ? '无法计算' : `±${swing.toFixed(2)}%`}（样本数：${String(records.length)}）`
    }
    case 'TRADE_BURST':
      return `秒级爆量成交：突发成交 ${String(records.length)} 笔`
    case 'ON_CHAIN_EVENT':
      return `链上转移：${String(records.length)} 笔巨鲸钱包划转`
    case 'CASE_HISTORY': {
      const similarity = caseSimilarityOf(first)
      return `相似案例：${similarity === undefined ? '相似度未知' : `L2 距离映射分数 ${similarity.toFixed(4)}（不是胜率）`}，事后 30 分钟 ${caseOutcomeText(caseOutcomeOf(first))}`
    }
    case 'MODEL_PREDICTION': {
      const prediction = modelPredictionOf(first)
      return `模型信号：${prediction.model}；${prediction.direction}；记录分数 ${prediction.score}；${prediction.semantics}`
    }
    default:
      return `${nodeTypeText(node.nodeType)}：${String(Object.keys(first).length)} 项字段`
  }
}

/** Evidence by how much the engine leaned on it; unknown relevance last. */
export const byRelevance = (nodes: readonly EvidenceNode[]): EvidenceNode[] =>
  nodes.toSorted((a, b) => (b.relevance ?? -1) - (a.relevance ?? -1))

/** Evidence by business time, oldest first; evidence without one last, in relevance order. */
export function byBusinessTime(
  nodes: readonly EvidenceNode[],
): { node: EvidenceNode; time: BusinessTime | undefined }[] {
  return byRelevance(nodes)
    .map((node) => ({ node, time: businessTimeOf(node) }))
    .toSorted((a, b) => {
      if (a.time === undefined || b.time === undefined)
        return Number(a.time === undefined) - Number(b.time === undefined)
      return a.time.start - b.time.start
    })
}
