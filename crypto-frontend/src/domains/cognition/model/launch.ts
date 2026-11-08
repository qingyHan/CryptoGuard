/**
 * What a page hands the investigation when someone asks it to look at something: the subject (a pair,
 * an alert, evidence nodes) and a question to start from. The question is only put in the composer —
 * it is never sent on the reader's behalf.
 *
 * Each turn sends the pair and the subject (kind, alert, evidence nodes; FR-02) for the investigation
 * to start from; the label and the moment show in the conversation's banner and in the question's text.
 */
import { normalizeSymbol } from '@/domains/market/model'

const LAUNCH_KINDS = ['GENERAL', 'ALERT', 'MARKET', 'ARBITRAGE', 'DATA_QUALITY', 'OPERATIONS', 'ANALYSIS'] as const

type LaunchKind = (typeof LAUNCH_KINDS)[number]

/** At most this many evidence nodes travel with a launch. */
const MAX_EVIDENCE_NODES = 20

export interface CopilotLaunch {
  kind: LaunchKind
  symbol: string
  /** The alert's business id (`alert-…`), when the launch is about one. */
  alertId: string | undefined
  /** The alert's record id in the database, kept apart from the business id. */
  alertRecordId: number | undefined
  /** The moment in question, epoch ms. */
  at: number | undefined
  evidenceNodeIds: readonly string[]
  /** The page it came from, such as `/dashboard`. */
  sourceRoute: string
  /** Where it came from, in words: shown in the banner. */
  label: string
  /** The question put in the composer, not sent. */
  initialMessage: string
}

export interface LaunchInput {
  kind?: string | undefined
  symbol?: string | undefined
  alertId?: string | number | undefined
  alertRecordId?: number | undefined
  at?: number | string | undefined
  evidenceNodeIds?: readonly string[] | string | undefined
  sourceRoute?: string | undefined
  label?: string | undefined
  initialMessage?: string | undefined
}

const DEFAULT_SYMBOL = 'BTC-USDT'

const DEFAULT_LABEL: Readonly<Record<LaunchKind, string>> = {
  GENERAL: '全局智能研判',
  ALERT: '来自预警研判',
  MARKET: '来自行情中心',
  ARBITRAGE: '来自套利监控',
  DATA_QUALITY: '来自质量隔离台',
  OPERATIONS: '来自运行总览',
  ANALYSIS: '来自深度分析',
}

const isKind = (value: string): value is LaunchKind => (LAUNCH_KINDS as readonly string[]).includes(value)

function momentOf(value: number | string | undefined): number | undefined {
  const parsed = typeof value === 'string' ? Date.parse(value) : value
  return parsed !== undefined && Number.isFinite(parsed) && parsed > 0 ? parsed : undefined
}

function nodesOf(value: readonly string[] | string | undefined): readonly string[] {
  const list = typeof value === 'string' ? value.split(',') : (value ?? [])
  const ids = list.map((id) => id.trim()).filter((id) => id !== '')
  return [...new Set(ids)].slice(0, MAX_EVIDENCE_NODES)
}

/** A launch in its normal form: a known kind, a normalized pair, trimmed text, de-duplicated nodes. */
export function copilotLaunchOf(input: LaunchInput): CopilotLaunch {
  const upper = (input.kind ?? '').trim().toUpperCase()
  const kind = isKind(upper) ? upper : 'GENERAL'
  const alertId = input.alertId === undefined ? '' : String(input.alertId).trim()
  const label = input.label?.trim() ?? ''
  const record = input.alertRecordId
  return Object.freeze({
    kind,
    symbol: normalizeSymbol(input.symbol ?? '') ?? DEFAULT_SYMBOL,
    alertId: alertId === '' ? undefined : alertId,
    alertRecordId: record !== undefined && Number.isSafeInteger(record) && record > 0 ? record : undefined,
    at: momentOf(input.at),
    evidenceNodeIds: Object.freeze(nodesOf(input.evidenceNodeIds)),
    sourceRoute: input.sourceRoute?.trim() ?? '',
    label: label === '' ? DEFAULT_LABEL[kind] : label,
    initialMessage: input.initialMessage?.trim() ?? '',
  })
}
