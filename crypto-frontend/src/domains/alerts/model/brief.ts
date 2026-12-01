/**
 * Sidecar 生成自动简报，Java 将其保存在 metadata.brief 并推送。
 * 保留既有两种字段拼写的读取边界；统计必须取得明确资格才能显示数字。
 */
import type { AlertBrief, BriefEvidence, HitRate, HitRateStatus } from './record'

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
  const winRate = finiteOf(either(value, 'winRate', 'win_rate'))
  const average = finiteOf(either(value, 'avgReturn30m', 'avg_return30m'))
  if (!countOf(count) || count === 0 || winRate === undefined || winRate < 0 || winRate > 1 || average === undefined) {
    return undefined
  }
  return {
    winRate,
    sampleCount: count,
    avgReturn30m: average,
  }
}

function historyStatusOf(value: unknown): HitRateStatus {
  switch (value) {
    case 'AVAILABLE':
    case 'EMPTY':
    case 'UNAVAILABLE':
    case 'NOT_APPLICABLE':
      return value
    default:
      return 'UNKNOWN'
  }
}

/** The automatic brief (`metadata.brief`, or a realtime push of one). */
export function briefOf(value: unknown): AlertBrief | undefined {
  if (!isRecord(value)) return undefined
  const grounded = value['grounded']
  const status = historyStatusOf(either(value, 'historicalHitRateStatus', 'historical_hit_rate_status'))
  const rawRate = either(value, 'historicalHitRate', 'historical_hit_rate')
  const hitRate = status === 'AVAILABLE' ? hitRateOf(rawRate) : undefined
  const contradictory = (status === 'EMPTY' || status === 'NOT_APPLICABLE') && rawRate !== null && rawRate !== undefined
  return {
    summary: textOf(value['summary']),
    recommendation: textOf(value['recommendation']),
    advisoryOnly: value['isAdvisoryOnly'] !== false,
    grounded: typeof grounded === 'boolean' ? grounded : undefined,
    dataMissingReason: textOf(either(value, 'dataMissingReason', 'data_missing_reason')),
    hitRate,
    hitRateStatus: contradictory || (status === 'AVAILABLE' && hitRate === undefined) ? 'UNAVAILABLE' : status,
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
