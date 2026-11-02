/**
 * The server's automatic brief on an alert, as it arrives in the record's `metadata.brief` or pushed on
 * `/topic/…/alert-brief`. It is written by the cognition sidecar (camelCase) or by the Java fallback
 * (snake_case in places), so every field is read by either spelling; an unreadable field is absent.
 */
import type { AlertBrief, BriefEvidence, HitRate } from './record'

type Fields = Readonly<Record<string, unknown>>

const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined

const finiteOf = (value: unknown): number | undefined =>
  typeof value === 'number' && Number.isFinite(value) ? value : undefined

const countOf = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0

/** An instant from ISO text or epoch milliseconds. */
function momentOf(value: unknown): number | undefined {
  if (typeof value === 'number') return Number.isFinite(value) && value > 0 ? value : undefined
  if (typeof value !== 'string') return undefined
  const parsed = Date.parse(value)
  return Number.isNaN(parsed) ? undefined : parsed
}

/** Reads a field by either of its spellings (the brief comes from Python and from Java). */
const either = (record: Fields, camel: string, snake: string): unknown => record[camel] ?? record[snake]

function evidenceOf(value: unknown): BriefEvidence[] {
  if (!Array.isArray(value)) return []
  return value.flatMap((item: unknown) => {
    if (!isRecord(item)) return []
    const nodeId = textOf(either(item, 'nodeId', 'node_id'))
    if (nodeId === undefined) return []
    return [
      {
        nodeId,
        toolName: textOf(either(item, 'toolName', 'tool_name')) ?? textOf(item['type']),
        source: textOf(item['source']),
        observedAt: momentOf(either(item, 'observedAt', 'observed_at')),
        provenance: (textOf(item['provenance']) ?? 'DERIVED').toUpperCase(),
        originalProvenance: textOf(either(item, 'originalProvenance', 'original_provenance')),
        normalized: textOf(either(item, 'provenanceWarning', 'provenance_warning')) !== undefined,
      },
    ]
  })
}

function hitRateOf(value: unknown): HitRate | undefined {
  if (!isRecord(value)) return undefined
  const count = either(value, 'sampleCount', 'sample_count')
  return {
    winRate: finiteOf(either(value, 'winRate', 'win_rate')),
    sampleCount: countOf(count) ? count : undefined,
    avgReturn30m: finiteOf(either(value, 'avgReturn30m', 'avg_return30m')),
  }
}

/** The automatic brief (`metadata.brief`, or a realtime push of one). */
export function briefOf(value: unknown): AlertBrief | undefined {
  if (!isRecord(value)) return undefined
  const grounded = value['grounded']
  return {
    summary: textOf(value['summary']),
    recommendation: textOf(value['recommendation']),
    advisoryOnly: value['isAdvisoryOnly'] !== false,
    grounded: typeof grounded === 'boolean' ? grounded : undefined,
    dataMissingReason: textOf(either(value, 'dataMissingReason', 'data_missing_reason')),
    hitRate: hitRateOf(either(value, 'historicalHitRate', 'historical_hit_rate')),
    evidence: evidenceOf(either(value, 'evidenceRefs', 'evidence_refs')),
  }
}

/** A pushed brief and the alert it is for (its business id, or its record id as text). */
export function briefPushOf(message: unknown): { alertId: string; brief: AlertBrief } | undefined {
  if (!isRecord(message)) return undefined
  const alertId =
    textOf(message['alertId']) ?? (typeof message['alertId'] === 'number' ? String(message['alertId']) : undefined)
  const brief = briefOf(message)
  return alertId === undefined || brief === undefined ? undefined : { alertId, brief }
}
