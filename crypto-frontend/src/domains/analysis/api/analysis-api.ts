import type { HttpClient } from '@/shared/lib/http'

import { confluenceFrom, type Confluence } from '../model/confluence'
import {
  attributionFrom,
  correlationFrom,
  exchangeFlowFrom,
  MAX_CORRELATION_SYMBOLS,
  type Attribution,
  type Correlation,
  type ExchangeFlow,
} from '../model/context'
import { pivotLevelsFrom, type PivotLevels } from '../model/levels'
import {
  driftFrom,
  governanceDecisionFrom,
  outcomesFrom,
  signalTimelineFrom,
  type DriftReading,
  type GovernanceDecision,
  type Outcomes,
  type SignalTimeline,
} from '../model/models'
import {
  governanceFrom,
  scorecardFrom,
  transitionResultFrom,
  type Governance,
  type RegistryAction,
  type Scorecard,
  type TransitionBody,
  type TransitionResult,
} from '../model/governance'
import { decisionQualityFrom, minutesOfTimeframe, type DecisionQuality } from '../model/quality'
import { reportFrom, type Report } from '../model/report'
import { riskDecisionFrom, type RiskDecision } from '../model/risk'
import { modelSignalsFrom, type ModelSignals } from '../model/signals'
import { levelFieldsOf, signalListOf } from './dto'
import { analysisEndpoints } from './endpoints'
import {
  CORRELATION_HOURS,
  DRIFT_LIMIT,
  FLOW_HOURS,
  FLOW_WINDOWS,
  GOVERNANCE_HOURS,
  KPI_LOOKBACK_HOURS,
  OUTCOME_LIMIT,
  SCORECARD_LIMIT,
  SIGNAL_LIMIT,
} from './refresh-policy'

/** The signals of the model in force for `symbol` at `timeframe` (no model named: the gate decides). */
export function fetchModelSignals(
  http: HttpClient,
  symbol: string,
  timeframe: string,
  signal: AbortSignal,
): Promise<ModelSignals> {
  return http.send(analysisEndpoints.signals, {
    query: { symbol, timeframe, limit: String(SIGNAL_LIMIT) },
    signal,
    parse: (data) => modelSignalsFrom(signalListOf(data)),
  })
}

/** Pivot levels of `symbol` over the last `hours`. */
export function fetchPivotLevels(
  http: HttpClient,
  symbol: string,
  hours: number,
  signal: AbortSignal,
): Promise<PivotLevels> {
  return http.send(analysisEndpoints.levels, {
    params: { symbol },
    query: { hours: String(hours) },
    signal,
    parse: (data) => pivotLevelsFrom(levelFieldsOf(data)),
  })
}

const asQuery = (values: Readonly<Record<string, string | number>>): Readonly<Record<string, string>> =>
  Object.fromEntries(Object.entries(values).map(([key, value]) => [key, String(value)]))

export function fetchReport(http: HttpClient, symbol: string, signal: AbortSignal): Promise<Report> {
  return http.send(analysisEndpoints.report, { params: { symbol }, signal, parse: reportFrom })
}

export function fetchConfluence(http: HttpClient, symbol: string, signal: AbortSignal): Promise<Confluence> {
  return http.send(analysisEndpoints.confluence, { query: { symbol }, signal, parse: confluenceFrom })
}

/** The decision with the backend's own account and risk settings (none are sent). */
export function fetchRiskDecision(http: HttpClient, symbol: string, signal: AbortSignal): Promise<RiskDecision> {
  return http.send(analysisEndpoints.riskDecision, { query: { symbol }, signal, parse: riskDecisionFrom })
}

/** Every signal of the model in force, holds included, for the timeline. */
export function fetchSignalTimeline(
  http: HttpClient,
  symbol: string,
  timeframe: string,
  signal: AbortSignal,
): Promise<SignalTimeline> {
  return http.send(analysisEndpoints.signals, {
    query: asQuery({ symbol, timeframe, limit: SIGNAL_LIMIT }),
    signal,
    parse: signalTimelineFrom,
  })
}

/** 2 to 20 pairs (the backend refuses more); the promise rejects with a RangeError otherwise. */
export async function fetchCorrelation(
  http: HttpClient,
  symbols: readonly string[],
  signal: AbortSignal,
): Promise<Correlation> {
  if (symbols.length < 2 || symbols.length > MAX_CORRELATION_SYMBOLS) {
    throw new RangeError(`Correlation takes 2–${String(MAX_CORRELATION_SYMBOLS)} pairs.`)
  }
  return http.send(analysisEndpoints.correlation, {
    query: asQuery({ symbols: symbols.join(','), hours: CORRELATION_HOURS }),
    signal,
    parse: correlationFrom,
  })
}

export function fetchExchangeFlow(http: HttpClient, symbol: string, signal: AbortSignal): Promise<ExchangeFlow> {
  return http.send(analysisEndpoints.exchangeFlow, {
    query: asQuery({ symbol, recentHours: FLOW_HOURS, limit: FLOW_WINDOWS }),
    signal,
    parse: exchangeFlowFrom,
  })
}

export function fetchDrift(http: HttpClient, symbol: string, signal: AbortSignal): Promise<readonly DriftReading[]> {
  return http.send(analysisEndpoints.drift, {
    query: asQuery({ symbol, limit: DRIFT_LIMIT }),
    signal,
    parse: driftFrom,
  })
}

/** The outcomes of the model in force; no window is asked for, so each row says its own. */
export function fetchOutcomes(http: HttpClient, symbol: string, signal: AbortSignal): Promise<Outcomes> {
  return http.send(analysisEndpoints.outcomes, {
    query: asQuery({ symbol, limit: OUTCOME_LIMIT }),
    signal,
    parse: outcomesFrom,
  })
}

export function fetchGovernanceDecision(
  http: HttpClient,
  symbol: string,
  signal: AbortSignal,
): Promise<GovernanceDecision> {
  return http.send(analysisEndpoints.governance, {
    query: asQuery({ symbol, recentHours: GOVERNANCE_HOURS }),
    signal,
    parse: governanceDecisionFrom,
  })
}

/** The whole governance view of `symbol` over the last `hours`. */
export function fetchGovernance(
  http: HttpClient,
  symbol: string,
  hours: number,
  signal: AbortSignal,
): Promise<Governance> {
  return http.send(analysisEndpoints.governance, {
    query: asQuery({ symbol, recentHours: hours }),
    signal,
    parse: governanceFrom,
  })
}

/** The scorecards of the model in force and of every model compared, over the last `hours`. */
export function fetchScorecard(
  http: HttpClient,
  symbol: string,
  hours: number,
  signal: AbortSignal,
): Promise<Scorecard> {
  return http.send(analysisEndpoints.scorecard, {
    query: asQuery({ symbol, recentHours: hours, limit: SCORECARD_LIMIT }),
    signal,
    parse: scorecardFrom,
  })
}

const TRANSITION_ENDPOINT = {
  approve: analysisEndpoints.approveArtifact,
  promote: analysisEndpoints.promoteArtifact,
  rollback: analysisEndpoints.rollbackArtifact,
} as const

/** A registry transition; the body goes as it is, the server records its own operator. */
export function transitionArtifact(
  http: HttpClient,
  action: RegistryAction,
  body: TransitionBody,
): Promise<TransitionResult> {
  return http.send(TRANSITION_ENDPOINT[action], { body, parse: transitionResultFrom })
}

export function fetchAttribution(http: HttpClient, runId: string, signal: AbortSignal): Promise<Attribution> {
  return http.send(analysisEndpoints.attribution, { params: { runId }, signal, parse: attributionFrom })
}

/** The KPIs for `symbol`, their outcome window following the page's timeframe. */
export function fetchDecisionQuality(
  http: HttpClient,
  symbol: string,
  timeframe: string,
  signal: AbortSignal,
): Promise<DecisionQuality> {
  const minutes = minutesOfTimeframe(timeframe)
  return http.send(analysisEndpoints.decisionQuality, {
    query: {
      symbol,
      ...(minutes === undefined ? {} : { decisionQualityOutcomeHorizonMinutes: String(minutes) }),
      decisionQualityLookbackHours: String(KPI_LOOKBACK_HOURS),
      decisionQualityWindowAnchor: 'DECISION_TRIGGER_TS_MS',
      paperTradingInterval: timeframe,
    },
    signal,
    parse: decisionQualityFrom,
  })
}
