/**
 * The investigation's saved conversations (sidecar chat store), and what the two local commands answer:
 * `/rule` compiles a sentence into a CEP rule and tries it on recent candles; `/replay` asks how the
 * market would have moved without one whale trade. The local commands are not part of a session: their
 * results are shown in the conversation but never saved with it.
 */
import type { KpiEvent } from './audit'
import type { AgentReply } from './reply'

export interface ChatSession {
  sessionId: string
  title: string | undefined
  symbol: string | undefined
  messageCount: number | undefined
  /** Last change, or creation when it never changed; epoch ms. */
  updatedAt: number | undefined
}

/** A message of a saved conversation. */
export type StoredMessage =
  | { role: 'user'; messageId: string | undefined; text: string; at: number | undefined }
  | { role: 'agent'; reply: AgentReply }
  | { role: 'system'; messageId: string | undefined; text: string; at: number | undefined }

/** `/rule`: the compiled rule and how it would have fired on the candles the backend could read. */
export interface RuleTrial {
  status: string
  engine: string | undefined
  sampleBars: number | undefined
  /** Distinct bars with any unavailable metric; omission stays unknown. */
  unknownBars: number | undefined
  /** Counts per condition evaluation; several may belong to the same bar. */
  unknownReasons: readonly { reason: string; count: number }[]
  observedDays: number | undefined
  totalTriggers: number | undefined
  perDay: number | undefined
  /** When it would have fired, epoch ms, oldest first. */
  matchedAt: readonly number[]
  diagnostics: string | undefined
  limitations: readonly string[]
}

export const RULE_TRIAL_STATUS_TEXT: ReadonlyMap<string, string> = new Map([
  ['INSUFFICIENT_DATA', '没有可评估数据'],
  ['INCOMPLETE_DATA', '指标数据不完整'],
  ['NO_MATCHES', '未观测到匹配'],
  ['HIGH_FREQUENCY', '匹配频率偏高'],
  ['ADVISORY_PASS', '已完成近似评估'],
])

export const RULE_UNKNOWN_REASON_TEXT: ReadonlyMap<string, string> = new Map([
  ['INSUFFICIENT_HISTORY', '观察窗历史不足'],
  ['GAP', 'K 线缺根或未对齐'],
  ['INVALID_VALUE', '指标所需数值无效'],
  ['ZERO_BASELINE', '成交量基线为零'],
])

/** `/replay`: the real and the counterfactual track around the moment, and what the backend makes of it. */
export interface Replay {
  symbol: string
  /** The moment the trade was taken out at, epoch ms. */
  targetAt: number | undefined
  /** One point per minute, epoch ms. */
  times: readonly number[]
  realPrices: readonly number[]
  counterfactualPrices: readonly number[]
  realRsi: readonly number[]
  counterfactualRsi: readonly number[]
  narrative: string
  /** Whether the backend claims the trade caused the move (it does not: the replay is a sensitivity). */
  causalClaim: boolean
}

/** The reader's verdict on one answer, recorded as a KPI event. */
export type AnswerFeedback = 'HELPFUL' | 'MISLEADING' | 'ADOPTED' | 'IGNORED'

export const ANSWER_FEEDBACK_TEXT: Readonly<Record<AnswerFeedback, string>> = {
  HELPFUL: '有用',
  MISLEADING: '误导',
  ADOPTED: '采纳参考',
  IGNORED: '忽略',
}

/** Limits the backend sets on the local commands; a longer input is refused before it is sent. */
export const COMMAND_LIMITS = { rule: 4_000, symbol: 64, time: 64, txHash: 256 } as const

export type Command =
  | { kind: 'rule'; text: string }
  | { kind: 'replay'; txHash: string; at: number | undefined }
  | { kind: 'invalid'; reason: string }

/** A local time the reader wrote (`2026-10-21 11:35`), as epoch ms. */
function localMomentOf(text: string): number | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$/.exec(text.trim())
  if (match === null) return undefined
  const [, year, month, day, hour, minute, second = '0'] = match
  const at = new Date(Number(year), Number(month) - 1, Number(day), Number(hour), Number(minute), Number(second))
  return Number.isNaN(at.getTime()) ? undefined : at.getTime()
}

/**
 * What a message asks for when it starts with a local command: `/rule <sentence>` or
 * `/replay <transaction hash> [local time]`; anything else is a question for the investigation.
 */
export function commandOf(message: string): Command | undefined {
  const text = message.trim()
  if (text.startsWith('/rule')) {
    const rule = text.slice('/rule'.length).trim()
    if (rule === '')
      return { kind: 'invalid', reason: '请在 /rule 后写出规则，例如：/rule 5 分钟内上涨超过 2% 且成交量至少 2 倍' }
    if (rule.length > COMMAND_LIMITS.rule)
      return { kind: 'invalid', reason: `规则最多 ${String(COMMAND_LIMITS.rule)} 个字符` }
    return { kind: 'rule', text: rule }
  }
  if (text.startsWith('/replay')) {
    const [txHash = '', ...rest] = text.slice('/replay'.length).trim().split(/\s+/)
    if (txHash === '')
      return {
        kind: 'invalid',
        reason: '请在 /replay 后写出要剔除的交易哈希，可再写本地时间，例如：/replay 0xabc… 2026-10-21 11:35',
      }
    if (txHash.length > COMMAND_LIMITS.txHash) return { kind: 'invalid', reason: '交易哈希过长' }
    const when = rest.join(' ')
    if (when === '') return { kind: 'replay', txHash, at: undefined }
    const at = localMomentOf(when)
    return at === undefined
      ? { kind: 'invalid', reason: '时间写成「年-月-日 时:分」，例如 2026-10-21 11:35' }
      : { kind: 'replay', txHash, at }
  }
  return undefined
}

/** UTC wall-clock text to the second, as the replay endpoint reads its target time. */
export const utcSecondText = (at: number): string => new Date(at).toISOString().slice(0, 19).replace('T', ' ')

const traceSafe = (value: string): string => value.replaceAll(/[^\w.-]/g, '_')

/** `agent:<session>:<message>` with anything but letters, digits, `_`, `.` and `-` replaced. */
export function chatTraceIdOf(reply: AgentReply, receivedAt: number): string {
  const session = traceSafe(reply.sessionId ?? 'session-unknown')
  return `agent:${session}:${traceSafe(reply.messageId ?? `message-${String(receivedAt)}`)}`
}

/** What an answer's events say about it: unknown evidence stays null, never inferred. */
function answerExtraOf(reply: AgentReply, sessionId: string, receivedAt: number): Record<string, unknown> {
  return {
    source: 'agent-chat',
    sessionId: reply.sessionId ?? sessionId,
    messageId: reply.messageId ?? null,
    correlationId: reply.correlationId ?? null,
    grounded: reply.grounded ?? null,
    evidenceCount: reply.evidenceCount ?? null,
    dataMissingReason: reply.dataMissingReason ?? null,
    isTemplateFallback: reply.templateFallback === true,
    fallbackReason: reply.fallbackReason ?? null,
    stepCount: reply.steps.length,
    decisionTraceId: chatTraceIdOf(reply, receivedAt),
    decisionTriggerTimestamp: reply.createdAt ?? receivedAt,
  }
}

/** The answer a turn of the conversation produced, and what it was about. */
export interface AnswerSubject {
  reply: AgentReply
  sessionId: string
  /** When the answer arrived, epoch ms. */
  receivedAt: number
  symbol: string
  /** The alert the conversation is about (business id). */
  alertId: string | undefined
}

/** `agent_chat_response`: an answer arrived, `latencyMs` after the question was sent. */
export const chatResponseEvent = (subject: AnswerSubject, latencyMs: number): KpiEvent => ({
  eventType: 'agent_chat_response',
  alertId: subject.alertId,
  symbol: subject.symbol,
  latencyMs,
  clientTs: subject.receivedAt,
  extra: answerExtraOf(subject.reply, subject.sessionId, subject.receivedAt),
})

/** `agent_chat_feedback`: the reader's verdict on an answer. */
export const chatFeedbackEvent = (subject: AnswerSubject, feedback: AnswerFeedback, now: number): KpiEvent => ({
  eventType: 'agent_chat_feedback',
  alertId: subject.alertId,
  symbol: subject.symbol,
  latencyMs: undefined,
  clientTs: now,
  extra: { ...answerExtraOf(subject.reply, subject.sessionId, subject.receivedAt), feedback },
})
