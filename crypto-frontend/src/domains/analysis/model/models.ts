/**
 * The model's side of the analysis (AnalysisAdvancedController): its signals over time, the drift of
 * its features, how its past signals turned out, and the governance decision on which model is in
 * force. The signal, drift and outcome responses must carry `items`, a list of records; a response
 * without it is not one. Rates the backend writes as percentages (hit rate, outcome coverage, synthetic
 * exposure) are read as shares here; counts stay whole.
 */
import {
  countIn,
  isRecord,
  momentIn,
  numberIn,
  percentShareIn,
  recordAt,
  textIn,
  textsIn,
  type Fields,
} from '@/shared/lib/fields'

/** The `items` of a model response (signals, drift, outcomes), every one a record. */
export function modelItemsOf(data: unknown): { fields: Fields; items: Fields[] } {
  if (!isRecord(data)) throw new TypeError('The model response is not an object.')
  const items = data['items']
  if (!Array.isArray(items)) throw new TypeError('The model response has no list of items.')
  const records = items.map((item: unknown) => {
    if (!isRecord(item)) throw new TypeError('An item of the model response is not a record.')
    return item
  })
  return { fields: data, items: records }
}

type SignalSide = 'BUY' | 'SELL' | 'HOLD'

interface TimelineSignal {
  at: number
  side: SignalSide
  model: string | undefined
  /** 0–1. */
  score: number | undefined
  timeframe: string | undefined
}

export interface SignalTimeline {
  /** The timeframe the backend used (it answers 1m for any it does not serve). */
  timeframe: string | undefined
  model: string | undefined
  /** Oldest first. */
  signals: readonly TimelineSignal[]
}

const SIDES = new Set<string>(['BUY', 'SELL', 'HOLD'])

const isSide = (value: string | undefined): value is SignalSide => value !== undefined && SIDES.has(value)

/** GET /analysis/model/signals, every signal kept (holds included), oldest first. */
export function signalTimelineFrom(data: unknown): SignalTimeline {
  const { fields, items } = modelItemsOf(data)
  const signals = items.flatMap((item): TimelineSignal[] => {
    const side = textIn(item, 'signal')?.toUpperCase()
    const at = momentIn(item, 'ts', 'signal_ts', 'signalTs', 'timestamp')
    if (!isSide(side) || at === undefined) return []
    return [
      {
        at,
        side,
        model: textIn(item, 'model_name', 'modelName'),
        score: numberIn(item, 'score'),
        timeframe: textIn(item, 'timeframe'),
      },
    ]
  })
  return {
    timeframe: textIn(fields, 'timeframe'),
    model: textIn(fields, 'effectiveModel', 'model'),
    signals: signals.toSorted((a, b) => a.at - b.at),
  }
}

/** Drift states as the backend names them: by the drift score against its configured thresholds. */
export type DriftStatus = 'STABLE' | 'WARNING' | 'ALERT'

export const DRIFT_TEXT: Readonly<Record<DriftStatus, string>> = { STABLE: '稳定', WARNING: '预警', ALERT: '告警' }

export interface DriftReading {
  at: number
  model: string | undefined
  score: number | undefined
  rsiShift: number | undefined
  macdShift: number | undefined
  volShift: number | undefined
  /** Undefined for a state the backend did not name. */
  status: DriftStatus | undefined
}

/** The drift score thresholds the backend judges states by (FR-04): WARNING from `warn`, ALERT from `alert`. */
interface DriftThresholds {
  warn: number
  alert: number
  windowMinutes: number | undefined
}

export interface DriftReport {
  readings: readonly DriftReading[]
  /** Undefined when the backend did not say. */
  thresholds: DriftThresholds | undefined
}

/** GET /analysis/model/drift: the readings and the thresholds their states were judged by. */
export function driftReportFrom(data: unknown): DriftReport {
  const readings = driftFrom(data)
  const raw = isRecord(data) && isRecord(data['thresholds']) ? data['thresholds'] : undefined
  const warn = raw === undefined ? undefined : numberIn(raw, 'warn')
  const alert = raw === undefined ? undefined : numberIn(raw, 'alert')
  return {
    readings,
    thresholds:
      raw !== undefined && warn !== undefined && alert !== undefined
        ? { warn, alert, windowMinutes: countIn(raw, 'windowMinutes') }
        : undefined,
  }
}

/** The readings of GET /analysis/model/drift, oldest first. */
export function driftFrom(data: unknown): readonly DriftReading[] {
  const { items } = modelItemsOf(data)
  return items
    .flatMap((item): DriftReading[] => {
      const at = momentIn(item, 'ts', 'timestamp')
      if (at === undefined) return []
      const status = textIn(item, 'status')?.toUpperCase()
      return [
        {
          at,
          model: textIn(item, 'model_name', 'modelName'),
          score: numberIn(item, 'drift_score', 'driftScore'),
          rsiShift: numberIn(item, 'rsi_shift', 'rsiShift'),
          macdShift: numberIn(item, 'macd_shift', 'macdShift'),
          volShift: numberIn(item, 'vol_shift', 'volShift'),
          status: status === 'STABLE' || status === 'WARNING' || status === 'ALERT' ? status : undefined,
        },
      ]
    })
    .toSorted((a, b) => a.at - b.at)
}

interface OutcomeRow {
  evaluatedAt: number | undefined
  signalAt: number | undefined
  model: string | undefined
  signal: string | undefined
  outcome: string | undefined
  alignedReturnBps: number | undefined
  horizonMinutes: number | undefined
}

export interface Outcomes {
  /** ACTIVE (the model in force) or COMPARE (a model named in the request). */
  pathType: string | undefined
  sampleCount: number | undefined
  observedCount: number | undefined
  hitCount: number | undefined
  missCount: number | undefined
  neutralCount: number | undefined
  /** Shares (0–1). */
  hitRate: number | undefined
  coverage: number | undefined
  syntheticExposure: number | undefined
  avgReturnBps: number | undefined
  avgAlignedReturnBps: number | undefined
  /** Never negative: an adverse excursion. */
  avgMaxAdverseBps: number | undefined
  metricScope: string | undefined
  provenance: string | undefined
  /** The evaluation window of the rows: one value, several, or none known. */
  horizon: { kind: 'one'; minutes: number } | { kind: 'several'; minutes: readonly number[] } | { kind: 'unknown' }
  /** Newest first. */
  rows: readonly OutcomeRow[]
}

/** GET /analysis/model/outcomes. The summary's own `horizonMinutes` is 0 when none was asked for. */
export function outcomesFrom(data: unknown): Outcomes {
  const { fields, items } = modelItemsOf(data)
  const rows = items
    .map((item) => ({
      evaluatedAt: momentIn(item, 'evaluated_at', 'evaluatedAt'),
      signalAt: momentIn(item, 'signal_ts', 'signalTs'),
      model: textIn(item, 'model_name', 'modelName'),
      signal: textIn(item, 'signal'),
      outcome: textIn(item, 'outcome'),
      alignedReturnBps: numberIn(item, 'aligned_return_bps', 'alignedReturnBps'),
      horizonMinutes: countIn(item, 'horizon_minutes', 'horizonMinutes'),
    }))
    .toSorted((a, b) => (b.evaluatedAt ?? b.signalAt ?? 0) - (a.evaluatedAt ?? a.signalAt ?? 0))
  const windows = [
    ...new Set(rows.flatMap((row) => (row.horizonMinutes === undefined ? [] : [row.horizonMinutes]))),
  ].toSorted((a, b) => a - b)
  const mae = numberIn(fields, 'avgMaxAdverseExcursionBps')
  // Without a single sample the backend still writes its rates and averages as 0: they measure nothing.
  const sampleCount = countIn(fields, 'sampleCount')
  const measured = sampleCount !== undefined && sampleCount > 0
  const [only] = windows
  return {
    pathType: textIn(fields, 'pathType'),
    sampleCount,
    observedCount: countIn(fields, 'observedOutcomeCount'),
    hitCount: countIn(fields, 'hitCount'),
    missCount: countIn(fields, 'missCount'),
    neutralCount: countIn(fields, 'neutralCount'),
    hitRate: measured ? percentShareIn(fields, 'hitRate') : undefined,
    coverage: measured ? percentShareIn(fields, 'outcomeCoverage') : undefined,
    // The backend writes a literal 0 here and never measures it (AnalysisAdvancedController).
    syntheticExposure: undefined,
    avgReturnBps: measured ? numberIn(fields, 'avgReturnBps') : undefined,
    avgAlignedReturnBps: measured ? numberIn(fields, 'avgAlignedReturnBps') : undefined,
    avgMaxAdverseBps: measured && mae !== undefined ? Math.max(0, mae) : undefined,
    metricScope: textIn(fields, 'metricScope'),
    provenance: textIn(fields, 'provenance'),
    horizon:
      windows.length === 0
        ? { kind: 'unknown' }
        : windows.length === 1 && only !== undefined
          ? { kind: 'one', minutes: only }
          : { kind: 'several', minutes: windows },
    rows,
  }
}

/** The governance decision's states (ModelGateMonitorService), in words. */
export const GOVERNANCE_TEXT: Readonly<Record<string, string>> = {
  HOLD_CHAMPION: '保持冠军模型',
  PROMOTE_CHALLENGER: '晋升挑战者',
  ROLLBACK_TO_CHAMPION: '回滚到冠军模型',
  FOLLOW_SCORECARD: '跟随评分卡',
  OBSERVE_CHALLENGER: '观察挑战者',
  MANUAL_REVIEW: '需人工复核',
  NO_OUTCOME_DATA: '暂无后验数据',
}

export interface GovernanceDecision {
  status: string | undefined
  action: string | undefined
  selectedModel: string | undefined
  champion: string | undefined
  challenger: string | undefined
  rollbackRecommended: boolean | undefined
  manualReviewRequired: boolean | undefined
  reasons: readonly string[]
}

/** GET /analysis/model/governance: its decision (the rest belongs to the model governance page). */
export function governanceDecisionFrom(data: unknown): GovernanceDecision {
  if (!isRecord(data)) throw new TypeError('The governance response is not an object.')
  const decision = recordAt(recordAt(data, 'governance'), 'decision')
  const flag = (name: string): boolean | undefined => {
    const value = decision[name]
    return typeof value === 'boolean' ? value : undefined
  }
  return {
    status: textIn(decision, 'status'),
    action: textIn(decision, 'action'),
    selectedModel: textIn(decision, 'selectedModel'),
    champion: textIn(decision, 'effectiveChampionModel', 'registeredChampionModel'),
    challenger: textIn(decision, 'challengerModel'),
    rollbackRecommended: flag('rollbackRecommended'),
    manualReviewRequired: flag('manualReviewRequired'),
    reasons: textsIn(decision, 'reasons'),
  }
}
