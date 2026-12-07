/**
 * An alert as the alerts workspace handles it: the backend's record (`AlertRecordView`) with both of its
 * identities kept apart — the database id every action is addressed by, and the business id the
 * realtime brief and the investigation name it by — and the server's automatic brief when there is one.
 * A field the backend left out stays absent: no price, change or score is made up.
 */
import type { AlertSeverity } from './alert'

/** OPEN → ACKED (acknowledged, which the backend records as read) → RESOLVED. */
export type AlertLifecycle = 'open' | 'acked' | 'resolved'

export interface Fact {
  label: string
  value: string
  /** 值得读者关注的事实，例如明显的跨所价差。 */
  notable?: boolean
}

/** Records older than this many days are what purging expired alerts deletes (all of them, read or not). */
export const EXPIRY_DAYS = 30

export const LIFECYCLE_TEXT: Readonly<Record<AlertLifecycle, string>> = {
  open: '待处理',
  acked: '已确认',
  resolved: '已解除',
}

export const SEVERITY_TEXT: Readonly<Record<AlertSeverity, string>> = {
  critical: '严重',
  high: '高',
  medium: '中',
  low: '低',
}

/** A reference from the brief to a piece of evidence. */
export interface BriefEvidence {
  nodeId: string
  /** The tool that produced it, or its kind. */
  toolName: string | undefined
  source: string | undefined
  observedAt: number | undefined
  /** OBSERVED, DERIVED, SYNTHETIC or UNKNOWN. */
  provenance: string
  /** What the provenance was before the backend normalized it, when it had to. */
  originalProvenance: string | undefined
  normalized: boolean
}

/** 已获资格的同方向模型回标统计；三十分钟收益按方向对齐，未扣执行成本。 */
export interface HitRate {
  /** 0–1. */
  winRate: number
  sampleCount: number
  /** As a ratio: 0.008 is +0.80 %. */
  avgReturn30m: number
}

export type HitRateStatus = 'AVAILABLE' | 'EMPTY' | 'UNAVAILABLE' | 'NOT_APPLICABLE' | 'UNKNOWN'

/** The server's automatic brief on a high or critical alert (`metadata.brief`). */
export interface AlertBrief {
  summary: string | undefined
  recommendation: string | undefined
  /** Advice only, never an instruction to trade; the backend always says so. */
  advisoryOnly: boolean
  /** Whether project evidence backs it; undefined when the brief does not say. */
  grounded: boolean | undefined
  dataMissingReason: string | undefined
  hitRate: HitRate | undefined
  hitRateStatus: HitRateStatus
  evidence: BriefEvidence[]
}

export interface AlertRecord {
  /** The database id: what read, resolve and delete address. */
  recordId: number
  /** The business id (`alert-…`); the record id as text when the backend has none. */
  alertId: string
  type: string
  symbol: string | undefined
  severity: AlertSeverity | undefined
  lifecycle: AlertLifecycle
  unread: boolean
  message: string
  triggeredAt: number | undefined
  price: number | undefined
  /** In percent, as the backend sends it. */
  changePercent: number | undefined
  /** How many raw alerts this one stands for after deduplication (1 when it stands alone). */
  dedupCount: number
  firstSeenAt: number | undefined
  lastSeenAt: number | undefined
  suppressedUntil: number | undefined
  routingChannel: string | undefined
  sourceExchange: string | undefined
  /** Data-quality score, 0–1. */
  dqScore: number | undefined
  /** The type's own facts (thresholds, windows, legs), as the backend sent them. */
  metadata: Readonly<Record<string, unknown>>
  brief: AlertBrief | undefined
  /** The investigation's explanation, written back by the Why engine (`metadata.explanation`). */
  explanation: string | undefined
}

/** Where an exchange name or a composite source comes from, in words. */
const SOURCE_TEXT: Readonly<Record<string, string>> = {
  okx: 'OKX',
  binance: 'Binance',
  bybit: 'Bybit',
  composite: '跨交易所复合市场',
}

export function sourceText(source: string | undefined): string {
  if (source === undefined || source === '' || source.toLowerCase() === 'unknown') return '来源未知'
  return SOURCE_TEXT[source.toLowerCase()] ?? source
}

/** Why a brief lacks project evidence, in words. */
const MISSING_EVIDENCE_TEXT: Readonly<Record<string, string>> = {
  project_evidence_timeout: '工具取证超时',
  project_evidence_unavailable: '工具取证失败',
  project_evidence_empty: '未返回有效证据',
}

export const missingEvidenceText = (reason: string | undefined): string =>
  (reason === undefined ? undefined : MISSING_EVIDENCE_TEXT[reason]) ?? '缺少项目证据'

/** Digits to show a price with: more for a cheaper coin, so 0.000123 is not shown as 0.00. */
export function priceDigits(price: number): number {
  const size = Math.abs(price)
  if (size >= 100) return 2
  if (size >= 1) return 4
  if (size === 0) return 2
  return Math.min(10, Math.max(4, 2 - Math.floor(Math.log10(size)) + 2))
}

/**
 * The business id a pushed brief names may be either identity (the backend falls back to the record id
 * as text): it belongs to this alert when it matches either.
 */
export const isAlertNamed = (alert: AlertRecord, alertId: string): boolean =>
  alert.alertId === alertId || String(alert.recordId) === alertId
