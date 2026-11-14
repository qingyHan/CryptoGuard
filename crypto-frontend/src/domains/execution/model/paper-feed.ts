import { countIn, isRecord, momentIn, textIn } from '@/shared/lib/fields'

type PaperFeedStatus = 'current' | 'recovering' | 'waiting' | 'gap'
export type PaperFeedReason =
  | 'no-new-bar'
  | 'no-closed-bar'
  | 'missing-bar'
  | 'insufficient-history'
  | 'cursor-misaligned'
  | 'cursor-ahead'
  | 'interval-mismatch'
  | 'unsupported-strategy'

export interface PaperFeedProgress {
  status: PaperFeedStatus | undefined
  reason: PaperFeedReason | undefined
  checkedAt: number | undefined
  targetBarAt: number | undefined
  nextBarAt: number | undefined
  processed: number | undefined
  recovered: number | undefined
  totalRecovered: number | undefined
  lastRecoveryAt: number | undefined
  lastRecoveryFrom: number | undefined
  lastRecoveryTo: number | undefined
}

const STATUSES: ReadonlyMap<string, PaperFeedStatus> = new Map([
  ['CURRENT', 'current'],
  ['RECOVERING', 'recovering'],
  ['WAITING', 'waiting'],
  ['GAP', 'gap'],
])
const REASONS: ReadonlyMap<string, PaperFeedReason> = new Map([
  ['NO_NEW_BAR', 'no-new-bar'],
  ['NO_CLOSED_BAR', 'no-closed-bar'],
  ['MISSING_BAR', 'missing-bar'],
  ['INSUFFICIENT_HISTORY', 'insufficient-history'],
  ['CURSOR_MISALIGNED', 'cursor-misaligned'],
  ['CURSOR_AHEAD', 'cursor-ahead'],
  ['ACCOUNT_INTERVAL_MISMATCH', 'interval-mismatch'],
  ['UNSUPPORTED_STRATEGY', 'unsupported-strategy'],
])

/** Progress is an observation at checkedAt; an old successful check is not a promise about now. */
export function paperFeedProgressFrom(data: unknown): PaperFeedProgress | undefined {
  if (!isRecord(data)) return undefined
  const checkedAt = momentIn(data, 'evaluatedAt')
  const targetBarAt = momentIn(data, 'targetBarTimestamp')
  const processed = countIn(data, 'processedBars')
  const recovered = countIn(data, 'recoveredBars')
  const totalRecovered = countIn(data, 'totalRecoveredBars')
  const valid =
    checkedAt !== undefined &&
    checkedAt > 0 &&
    targetBarAt !== undefined &&
    targetBarAt > 0 &&
    processed !== undefined &&
    recovered !== undefined &&
    totalRecovered !== undefined &&
    recovered <= processed &&
    totalRecovered >= recovered
  return {
    status: valid ? STATUSES.get(textIn(data, 'status') ?? '') : undefined,
    reason: REASONS.get(textIn(data, 'reason') ?? ''),
    checkedAt,
    targetBarAt,
    nextBarAt: momentIn(data, 'nextBarTimestamp'),
    processed,
    recovered,
    totalRecovered,
    lastRecoveryAt: momentIn(data, 'lastRecoveryAt'),
    lastRecoveryFrom: momentIn(data, 'lastRecoveryFrom'),
    lastRecoveryTo: momentIn(data, 'lastRecoveryTo'),
  }
}
