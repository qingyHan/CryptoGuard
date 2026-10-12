const DEFAULTS = Object.freeze({
  totalDecisions: 0,
  acceptCount: 0,
  rejectCount: 0,
  unsureCount: 0,
  holdCount: 0,
  acceptedRecommendationRate: 0,
  mttdMs: 0,
  agentChatCount: 0,
  agentGroundedCount: 0,
  agentMissingEvidenceCount: 0,
  agentGroundedRate: 0,
  agentTraceableCount: 0,
  agentTraceableRate: 0,
  agentFeedbackCount: 0,
  agentHelpfulCount: 0,
  agentMisleadingCount: 0,
  agentHelpfulRate: 0,
  agentAdoptedCount: 0,
  agentIgnoredCount: 0,
  agentAdoptionRate: 0,
  decisionQualityFactCount: 0,
  decisionQualitySuggestionCount: 0,
  decisionQualityFeedbackLinkedCount: 0,
  decisionQualityOutcomeLinkedCount: 0,
  decisionQualityEvidenceLinkedCount: 0,
  decisionQualityFeedbackLinkedRate: 0,
  decisionQualityOutcomeLinkedRate: 0,
  decisionQualityEvidenceLinkedRate: 0,
  decisionQualityModelSignalSuggestionCount: 0,
  decisionQualityModelSignalOutcomeLinkedCount: 0,
  decisionQualityModelSignalOutcomeLinkedRate: 0,
  decisionQualityMinSuggestionCount: 30,
  decisionQualityMaxSyntheticOutcomeRate: 0.2,
  decisionQualitySyntheticOutcomeRate: 0,
  decisionQualityOutcomeEvaluatedCount: 0,
  decisionQualityOutcomeEvaluationCoverageRate: 0,
  decisionQualityOutcomeEvaluationInvalidCount: 0,
  decisionQualityOutcomeEvaluationInvalidRate: 0,
  decisionQualityAvgOutcomeEvaluationLagMs: 0,
  decisionQualityLatestOutcomeEvaluatedAtMs: 0,
  paperTradingSignalCount: 0,
  paperTradingRealtimeCount: 0,
  paperTradingManualCount: 0,
  paperTradingRealtimeRate: 0,
  paperTradingTraceableCount: 0,
  paperTradingTraceableRate: 0,
  paperTradingOutcomeCount: 0,
  paperTradingAvgReturnPct: 0,
  paperTradingAvgMaxDrawdownPct: 0,
  paperTradingAvgWinRatePct: 0,
  paperTradingDirectionEvaluatedCount: 0,
  paperTradingDirectionHitCount: 0,
  paperTradingDirectionHitRate: 0,
  paperTradingRiskEvaluatedCount: 0,
  paperTradingRiskBreachCount: 0,
  paperTradingRiskBreachRate: 0,
  paperTradingRiskBreachThresholdPct: 0,
  paperTradingFixedHorizonOutcomeCount: 0,
  paperTradingFixedHorizonHitRate: 0,
  paperTradingFixedHorizonAvgReturnBps: 0,
  paperTradingFixedHorizonAvgAlignedReturnBps: 0,
  paperTradingFixedHorizonAvgMaeBps: 0
})

const STRING_DEFAULTS = Object.freeze({
  decisionQualityReadinessStatus: 'INSUFFICIENT_SAMPLE',
  decisionQualityReadinessReason: 'suggestion_sample_below_minimum',
  decisionQualityScopeSymbol: 'ALL',
  decisionQualityScopeOutcomeHorizonMinutes: 'ALL',
  decisionQualityScopeLookbackHours: 'ALL',
  decisionQualityScopeWindowAnchor: 'DECISION_TRIGGER_TS_MS',
  paperTradingOutcomeMode: 'CUMULATIVE_SNAPSHOT',
  paperTradingRiskMetricType: 'SNAPSHOT_MAX_DRAWDOWN',
  paperTradingFixedHorizonOutcomeMode: 'FIXED_HORIZON',
  paperTradingFixedHorizonRiskMetricType: 'MAX_ADVERSE_EXCURSION',
  paperTradingFixedHorizonReadinessStatus: 'NO_SAMPLE',
  paperTradingFixedHorizonReadinessReason: 'no_completed_fixed_horizon_outcome',
  paperTradingScopeSymbol: 'ALL',
  paperTradingScopeFeedMode: 'ALL',
  paperTradingScopeSignalSource: 'ALL',
  paperTradingScopeStrategyType: 'ALL',
  paperTradingScopeInterval: 'ALL',
  paperTradingScopeAccountId: 'ALL'
})

const SOURCE_NUMBER_FIELDS = Object.freeze([
  'suggestionCount',
  'feedbackLinkedCount',
  'outcomeLinkedCount',
  'evidenceLinkedCount',
  'feedbackLinkedRate',
  'outcomeLinkedRate',
  'evidenceLinkedRate',
  'previousSuggestionCount',
  'previousOutcomeLinkedCount',
  'previousOutcomeLinkedRate',
  'outcomeLinkedRateDelta',
  'previousOutcomeHitRate',
  'outcomeHitRateDelta',
  'previousAvgOutcomeAlignedReturnBps',
  'avgOutcomeAlignedReturnBpsDelta',
  'previousAvgOutcomeMaeBps',
  'avgOutcomeMaeBpsDelta',
  'previousOutcomeReturnSampleCount',
  'previousOutcomeMaeSampleCount',
  'outcomeHitRate',
  'avgOutcomeAlignedReturnBps',
  'avgOutcomeMaeBps',
  'outcomeReturnSampleCount',
  'outcomeMaeSampleCount',
  'p10OutcomeAlignedReturnBps',
  'p50OutcomeAlignedReturnBps',
  'p95OutcomeMaeBps',
  'observedOutcomeCount',
  'derivedOutcomeCount',
  'syntheticOutcomeCount',
  'syntheticOutcomeRate'
])

const hasValue = (value) => value !== undefined && value !== null && value !== ''
const numberOr = (value, fallback = 0) => {
  if (!hasValue(value) || typeof value === 'boolean' || typeof value === 'object') return fallback
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric : fallback
}

export const createDecisionFeedbackKpiState = () => ({
  ...DEFAULTS,
  ...STRING_DEFAULTS,
  decisionQualitySourceBreakdown: []
})

export const applyDecisionFeedbackKpiPayload = (target, payload) => {
  const data = payload?.data || payload || {}

  for (const [field, fallback] of Object.entries(DEFAULTS)) {
    target[field] = numberOr(data[field], fallback)
  }
  for (const [field, fallback] of Object.entries(STRING_DEFAULTS)) {
    target[field] = hasValue(data[field]) ? data[field] : fallback
  }

  target.unsureCount = numberOr(data.unsureCount ?? data.holdCount)
  target.holdCount = numberOr(data.holdCount ?? data.unsureCount)
  target.decisionQualitySourceBreakdown = Array.isArray(data.decisionQualitySourceBreakdown)
    ? data.decisionQualitySourceBreakdown.map((row) => {
        const normalized = {
          decisionSource: row?.decisionSource || 'UNKNOWN',
          readinessStatus: row?.readinessStatus || 'INSUFFICIENT_SAMPLE',
          readinessReason: row?.readinessReason || 'suggestion_sample_below_minimum',
          minSuggestionCount: numberOr(row?.minSuggestionCount, 30),
          maxSyntheticOutcomeRate: numberOr(row?.maxSyntheticOutcomeRate, 0.2)
        }
        for (const field of SOURCE_NUMBER_FIELDS) normalized[field] = numberOr(row?.[field])
        return normalized
      })
    : []

  return target
}
