/**
 * What the Why report records about how it was used: KPI events (viewed, how long, which evidence was
 * followed, the verdict given) and the reader's verdict itself. Every event names the alert by its
 * business id; times sent to the backend's `LocalDateTime` fields are UTC wall-clock text, its own
 * convention.
 */
import { byRelevance, type WhyReport } from './why'

export type Verdict = 'ACCEPT' | 'REJECT' | 'UNSURE'

export const VERDICT_TEXT: Readonly<Record<Verdict, string>> = { ACCEPT: '接纳', REJECT: '否决', UNSURE: '存疑' }

/** At most this many characters of rationale travel with a verdict. */
export const RATIONALE_LIMIT = 200

type KpiEventType =
  | 'alert_view'
  | 'alert_view_duration'
  | 'evidence_drilldown'
  | 'alert_action'
  | 'agent_chat_response'
  | 'agent_chat_feedback'
  | 'paper_trading_signal'

export interface KpiEvent {
  eventType: KpiEventType
  /** The alert's business id, when the event is about one. */
  alertId: string | undefined
  symbol: string | undefined
  latencyMs: number | undefined
  clientTs: number
  extra: Readonly<Record<string, unknown>>
}

/** The alert a report is about, and when the reader opened it. */
export interface AuditSubject {
  alertId: string
  symbol: string | undefined
  triggeredAt: number | undefined
  openedAt: number
  /** The evidence the automatic brief cited. */
  briefEvidenceIds: readonly string[]
}

/** `alert:<id>` with anything but letters, digits, `_`, `.` and `-` replaced. */
export const decisionTraceIdOf = (alertId: string): string => `alert:${alertId.replaceAll(/[^\w.-]/g, '_')}`

/** The audit fields every event of a report carries: which report, which evidence, from where. */
export function auditExtraOf(subject: AuditSubject, report: WhyReport | undefined): Record<string, unknown> {
  const nodes = report === undefined ? [] : byRelevance(report.nodes)
  const count = (provenance: string): number => nodes.filter((node) => node.provenance === provenance).length
  return {
    traceId: report?.correlationId ?? null,
    decisionTraceId: decisionTraceIdOf(subject.alertId),
    decisionTriggerTimestamp: subject.triggeredAt ?? subject.openedAt,
    model: report?.model ?? null,
    evidenceCount: report === undefined ? null : nodes.length,
    observedCount: count('OBSERVED'),
    derivedCount: count('DERIVED'),
    syntheticCount: count('SYNTHETIC'),
    unknownCount: count('UNKNOWN'),
    nodeIds: nodes.map((node) => node.nodeId),
    briefEvidenceNodeIds: [...subject.briefEvidenceIds],
  }
}

/** UTC wall-clock text to the second, as the backend's `LocalDateTime` fields read it. */
export const utcWallClock = (at: number): string => new Date(at).toISOString().slice(0, 19)

export interface FeedbackBody {
  alertId: string
  symbol: string | undefined
  alertTime: string | undefined
  readTime: string
  decisionTime: string
  decisionAction: Verdict
  userFeedback: string
}

export function feedbackBodyOf(subject: AuditSubject, verdict: Verdict, rationale: string, now: number): FeedbackBody {
  return {
    alertId: subject.alertId,
    symbol: subject.symbol,
    alertTime: subject.triggeredAt === undefined ? undefined : utcWallClock(subject.triggeredAt),
    readTime: utcWallClock(subject.openedAt),
    decisionTime: utcWallClock(now),
    decisionAction: verdict,
    userFeedback: rationale.trim().slice(0, RATIONALE_LIMIT),
  }
}
