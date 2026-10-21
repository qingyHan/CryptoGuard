import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import {
  fetchAttribution,
  fetchConfluence,
  fetchCorrelation,
  fetchDecisionQuality,
  fetchDrift,
  fetchExchangeFlow,
  fetchGovernanceDecision,
  fetchModelSignals,
  fetchOutcomes,
  fetchPivotLevels,
  fetchReport,
  fetchRiskDecision,
  fetchSignalTimeline,
} from './analysis-api'
import { ANALYSIS_REFRESH_MS, CONTEXT_REFRESH_MS, MODEL_REFRESH_MS } from './refresh-policy'

/**
 * Every key names the pair (and the timeframe where the answer depends on it), so a late answer for
 * the pair the reader left is filed under that pair and never shown for the new one. Each read fails
 * on its own and keeps its last answer; failures are not retried between refreshes.
 */
const analysisKeys = {
  all: ['analysis'] as const,
  signals: (symbol: string, timeframe: string) => [...analysisKeys.all, 'signals', symbol, timeframe] as const,
  levels: (symbol: string, hours: number) => [...analysisKeys.all, 'levels', symbol, hours] as const,
  of: (name: string, ...parts: readonly string[]) => [...analysisKeys.all, name, ...parts] as const,
}

/** The model signals of `symbol` at `timeframe`, read again every minute. */
const signalsQuery = (platform: Platform, symbol: string, timeframe: string) =>
  queryOptions({
    queryKey: analysisKeys.signals(symbol, timeframe),
    queryFn: ({ signal }) => fetchModelSignals(clientOf(platform.transport), symbol, timeframe, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

/** The pivot levels of `symbol` over `hours`, read again every minute. */
const levelsQuery = (platform: Platform, symbol: string, hours: number) =>
  queryOptions({
    queryKey: analysisKeys.levels(symbol, hours),
    queryFn: ({ signal }) => fetchPivotLevels(clientOf(platform.transport), symbol, hours, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

const reportQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('report', symbol),
    queryFn: ({ signal }) => fetchReport(clientOf(platform.transport), symbol, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

const confluenceQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('confluence', symbol),
    queryFn: ({ signal }) => fetchConfluence(clientOf(platform.transport), symbol, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

const riskDecisionQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('risk-decision', symbol),
    queryFn: ({ signal }) => fetchRiskDecision(clientOf(platform.transport), symbol, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

const timelineQuery = (platform: Platform, symbol: string, timeframe: string) =>
  queryOptions({
    queryKey: analysisKeys.of('timeline', symbol, timeframe),
    queryFn: ({ signal }) => fetchSignalTimeline(clientOf(platform.transport), symbol, timeframe, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

const correlationQuery = (platform: Platform, symbols: readonly string[]) =>
  queryOptions({
    queryKey: analysisKeys.of('correlation', ...symbols),
    queryFn: ({ signal }) => fetchCorrelation(clientOf(platform.transport), symbols, signal),
    refetchInterval: CONTEXT_REFRESH_MS,
    retry: false,
  })

const exchangeFlowQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('exchange-flow', symbol),
    queryFn: ({ signal }) => fetchExchangeFlow(clientOf(platform.transport), symbol, signal),
    refetchInterval: CONTEXT_REFRESH_MS,
    retry: false,
  })

const driftQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('drift', symbol),
    queryFn: ({ signal }) => fetchDrift(clientOf(platform.transport), symbol, signal),
    refetchInterval: MODEL_REFRESH_MS,
    retry: false,
  })

const outcomesQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('outcomes', symbol),
    queryFn: ({ signal }) => fetchOutcomes(clientOf(platform.transport), symbol, signal),
    refetchInterval: MODEL_REFRESH_MS,
    retry: false,
  })

const governanceQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: analysisKeys.of('governance', symbol),
    queryFn: ({ signal }) => fetchGovernanceDecision(clientOf(platform.transport), symbol, signal),
    refetchInterval: MODEL_REFRESH_MS,
    retry: false,
  })

/** ADMIN and OPS only: the page asks for it only for them. */
const decisionQualityQuery = (platform: Platform, symbol: string, timeframe: string) =>
  queryOptions({
    queryKey: analysisKeys.of('decision-quality', symbol, timeframe),
    queryFn: ({ signal }) => fetchDecisionQuality(clientOf(platform.transport), symbol, timeframe, signal),
    refetchInterval: MODEL_REFRESH_MS,
    retry: false,
  })

/** A finished run does not change: read once. */
const attributionQuery = (platform: Platform, runId: string) =>
  queryOptions({
    queryKey: analysisKeys.of('attribution', runId),
    queryFn: ({ signal }) => fetchAttribution(clientOf(platform.transport), runId, signal),
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  })

export const analysisQueries = {
  signals: signalsQuery,
  levels: levelsQuery,
  report: reportQuery,
  confluence: confluenceQuery,
  riskDecision: riskDecisionQuery,
  timeline: timelineQuery,
  correlation: correlationQuery,
  exchangeFlow: exchangeFlowQuery,
  drift: driftQuery,
  outcomes: outcomesQuery,
  governance: governanceQuery,
  decisionQuality: decisionQualityQuery,
  attribution: attributionQuery,
}
