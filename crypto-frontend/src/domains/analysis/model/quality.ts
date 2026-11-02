/**
 * Decision-quality KPIs (`GET /cognition/kpi`, ADMIN and OPS only): how alert verdicts, investigation
 * answers, suggestions and paper-trading signals turned out. Every rate here is a share (0–1) already,
 * unlike the model outcome rates. A field that is missing or not a number is unknown — shown as such —
 * never a zero: a quality figure of 0 must mean the backend measured 0. Zero itself is kept.
 */
import { isRecord, numberIn, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

/** The figures of the report, by the backend's field name. */
export type KpiFigure =
  | 'totalDecisions'
  | 'acceptCount'
  | 'rejectCount'
  | 'unsureCount'
  | 'acceptedRecommendationRate'
  | 'mttdMs'
  | 'agentChatCount'
  | 'agentGroundedRate'
  | 'agentTraceableRate'
  | 'agentFeedbackCount'
  | 'agentHelpfulRate'
  | 'agentMisleadingCount'
  | 'agentAdoptionRate'
  | 'decisionQualitySuggestionCount'
  | 'decisionQualityFactCount'
  | 'decisionQualityFeedbackLinkedRate'
  | 'decisionQualityOutcomeLinkedRate'
  | 'decisionQualityEvidenceLinkedRate'
  | 'decisionQualityOutcomeEvaluationCoverageRate'
  | 'decisionQualityOutcomeEvaluationInvalidRate'
  | 'decisionQualityAvgOutcomeEvaluationLagMs'
  | 'decisionQualityLatestOutcomeEvaluatedAtMs'
  | 'decisionQualitySyntheticOutcomeRate'
  | 'decisionQualityMinSuggestionCount'
  | 'decisionQualityMaxSyntheticOutcomeRate'
  | 'paperTradingSignalCount'
  | 'paperTradingOutcomeCount'
  | 'paperTradingRealtimeRate'
  | 'paperTradingTraceableRate'
  | 'paperTradingDirectionEvaluatedCount'
  | 'paperTradingDirectionHitRate'
  | 'paperTradingRiskEvaluatedCount'
  | 'paperTradingRiskBreachRate'
  | 'paperTradingRiskBreachThresholdPct'
  | 'paperTradingAvgReturnPct'
  | 'paperTradingAvgMaxDrawdownPct'
  | 'paperTradingFixedHorizonOutcomeCount'
  | 'paperTradingFixedHorizonHitRate'
  | 'paperTradingFixedHorizonAvgReturnBps'
  | 'paperTradingFixedHorizonAvgAlignedReturnBps'
  | 'paperTradingFixedHorizonAvgMaeBps'

const FIGURES: readonly KpiFigure[] = [
  'totalDecisions',
  'acceptCount',
  'rejectCount',
  'unsureCount',
  'acceptedRecommendationRate',
  'mttdMs',
  'agentChatCount',
  'agentGroundedRate',
  'agentTraceableRate',
  'agentFeedbackCount',
  'agentHelpfulRate',
  'agentMisleadingCount',
  'agentAdoptionRate',
  'decisionQualitySuggestionCount',
  'decisionQualityFactCount',
  'decisionQualityFeedbackLinkedRate',
  'decisionQualityOutcomeLinkedRate',
  'decisionQualityEvidenceLinkedRate',
  'decisionQualityOutcomeEvaluationCoverageRate',
  'decisionQualityOutcomeEvaluationInvalidRate',
  'decisionQualityAvgOutcomeEvaluationLagMs',
  'decisionQualityLatestOutcomeEvaluatedAtMs',
  'decisionQualitySyntheticOutcomeRate',
  'decisionQualityMinSuggestionCount',
  'decisionQualityMaxSyntheticOutcomeRate',
  'paperTradingSignalCount',
  'paperTradingOutcomeCount',
  'paperTradingRealtimeRate',
  'paperTradingTraceableRate',
  'paperTradingDirectionEvaluatedCount',
  'paperTradingDirectionHitRate',
  'paperTradingRiskEvaluatedCount',
  'paperTradingRiskBreachRate',
  'paperTradingRiskBreachThresholdPct',
  'paperTradingAvgReturnPct',
  'paperTradingAvgMaxDrawdownPct',
  'paperTradingFixedHorizonOutcomeCount',
  'paperTradingFixedHorizonHitRate',
  'paperTradingFixedHorizonAvgReturnBps',
  'paperTradingFixedHorizonAvgAlignedReturnBps',
  'paperTradingFixedHorizonAvgMaeBps',
]

export interface SourceQuality {
  source: string
  readiness: string | undefined
  suggestionCount: number | undefined
  outcomeLinkedCount: number | undefined
  feedbackLinkedRate: number | undefined
  outcomeLinkedRate: number | undefined
  outcomeLinkedRateDelta: number | undefined
  outcomeHitRate: number | undefined
  outcomeHitRateDelta: number | undefined
  avgAlignedReturnBps: number | undefined
  avgAlignedReturnBpsDelta: number | undefined
  avgMaeBps: number | undefined
  p10AlignedReturnBps: number | undefined
  p50AlignedReturnBps: number | undefined
  p95MaeBps: number | undefined
  syntheticOutcomeRate: number | undefined
}

/** Whether the fixed-horizon replay of paper trading has anything to say. */
type FixedHorizon =
  | { state: 'unavailable'; reason: string | undefined }
  | { state: 'no-sample' }
  | {
      state: 'ready'
      count: number
      hitRate: number | undefined
      avgReturnBps: number | undefined
      avgAlignedReturnBps: number | undefined
      /** Never negative. */
      avgMaeBps: number | undefined
    }

export interface DecisionQuality {
  figure: (name: KpiFigure) => number | undefined
  readiness: string | undefined
  readinessReason: string | undefined
  scope: {
    symbol: string | undefined
    horizonMinutes: string | undefined
    lookbackHours: string | undefined
    anchor: string | undefined
  }
  fixedHorizon: FixedHorizon
  sources: readonly SourceQuality[]
}

function sourceOf(row: Fields): SourceQuality {
  return {
    source: textIn(row, 'decisionSource') ?? 'UNKNOWN',
    readiness: textIn(row, 'readinessStatus'),
    suggestionCount: numberIn(row, 'suggestionCount'),
    outcomeLinkedCount: numberIn(row, 'outcomeLinkedCount'),
    feedbackLinkedRate: numberIn(row, 'feedbackLinkedRate'),
    outcomeLinkedRate: numberIn(row, 'outcomeLinkedRate'),
    outcomeLinkedRateDelta: numberIn(row, 'outcomeLinkedRateDelta'),
    outcomeHitRate: numberIn(row, 'outcomeHitRate'),
    outcomeHitRateDelta: numberIn(row, 'outcomeHitRateDelta'),
    avgAlignedReturnBps: numberIn(row, 'avgOutcomeAlignedReturnBps'),
    avgAlignedReturnBpsDelta: numberIn(row, 'avgOutcomeAlignedReturnBpsDelta'),
    avgMaeBps: numberIn(row, 'avgOutcomeMaeBps'),
    p10AlignedReturnBps: numberIn(row, 'p10OutcomeAlignedReturnBps'),
    p50AlignedReturnBps: numberIn(row, 'p50OutcomeAlignedReturnBps'),
    p95MaeBps: numberIn(row, 'p95OutcomeMaeBps'),
    syntheticOutcomeRate: numberIn(row, 'syntheticOutcomeRate'),
  }
}

function fixedHorizonOf(data: Fields): FixedHorizon {
  if (textIn(data, 'paperTradingFixedHorizonReadinessStatus') === 'UNAVAILABLE') {
    return { state: 'unavailable', reason: textIn(data, 'paperTradingFixedHorizonReadinessReason') }
  }
  const count = numberIn(data, 'paperTradingFixedHorizonOutcomeCount')
  if (count === undefined || count <= 0) return { state: 'no-sample' }
  const mae = numberIn(data, 'paperTradingFixedHorizonAvgMaeBps')
  return {
    state: 'ready',
    count,
    hitRate: numberIn(data, 'paperTradingFixedHorizonHitRate'),
    avgReturnBps: numberIn(data, 'paperTradingFixedHorizonAvgReturnBps'),
    avgAlignedReturnBps: numberIn(data, 'paperTradingFixedHorizonAvgAlignedReturnBps'),
    avgMaeBps: mae === undefined ? undefined : Math.max(0, mae),
  }
}

/** GET /cognition/kpi. `holdCount` is the older name of `unsureCount`. */
export function decisionQualityFrom(data: unknown): DecisionQuality {
  if (!isRecord(data)) throw new TypeError('The KPI report is not an object.')
  const figures = new Map<KpiFigure, number | undefined>(FIGURES.map((name) => [name, numberIn(data, name)]))
  figures.set('unsureCount', numberIn(data, 'unsureCount', 'holdCount'))
  return {
    figure: (name) => figures.get(name),
    readiness: textIn(data, 'decisionQualityReadinessStatus'),
    readinessReason: textIn(data, 'decisionQualityReadinessReason'),
    scope: {
      symbol: textIn(data, 'decisionQualityScopeSymbol'),
      horizonMinutes:
        textIn(data, 'decisionQualityScopeOutcomeHorizonMinutes') ??
        numberIn(data, 'decisionQualityScopeOutcomeHorizonMinutes')?.toString(),
      lookbackHours:
        textIn(data, 'decisionQualityScopeLookbackHours') ??
        numberIn(data, 'decisionQualityScopeLookbackHours')?.toString(),
      anchor: textIn(data, 'decisionQualityScopeWindowAnchor'),
    },
    fixedHorizon: fixedHorizonOf(data),
    sources: recordsIn(data, 'decisionQualitySourceBreakdown').map(sourceOf),
  }
}

export const READINESS_TEXT: Readonly<Record<string, string>> = {
  READY: '可审查',
  INSUFFICIENT_SAMPLE: '样本不足',
  NO_OUTCOME: '结果缺失',
  HIGH_SYNTHETIC: '合成偏高',
}

/** The page's timeframe as the minutes of the KPI's outcome window (`1h` → 60). */
export function minutesOfTimeframe(timeframe: string): number | undefined {
  const match = /^(\d{1,4})([mhd])$/.exec(timeframe)
  if (match === null) return undefined
  const [, amount = '0', unit = 'm'] = match
  const per: Readonly<Record<string, number>> = { m: 1, h: 60, d: 1440 }
  return Number(amount) * (per[unit] ?? 1)
}
