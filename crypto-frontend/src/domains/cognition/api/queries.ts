import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { FeedbackBody, KpiEvent } from '../model/audit'
import type { ChatTurn } from '../model/turn'
import { askAgent } from './chat-api'
import { fetchWhyReport, recordKpiEvent, submitFeedback } from './why-api'

const cognitionKeys = {
  all: ['cognition'] as const,
  why: (recordId: number) => [...cognitionKeys.all, 'why', recordId] as const,
}

/**
 * One turn of the investigation. Never retried: once the server answered with a stream it may have
 * started the turn (the one safe retry, as JSON, happens inside `askAgent`).
 */
const askMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (turn: ChatTurn) => askAgent(clientOf(platform.transport), turn),
    retry: false,
  })

/**
 * The Why report on one alert. The engine builds it on request (and writes its summary back to the
 * alert), so a report is read once per opening and kept; asking again is the reader's choice.
 */
const whyQuery = (platform: Platform, recordId: number) =>
  queryOptions({
    queryKey: cognitionKeys.why(recordId),
    queryFn: ({ signal }) => fetchWhyReport(clientOf(platform.transport), recordId, signal),
    staleTime: Number.POSITIVE_INFINITY,
    gcTime: 0,
    retry: false,
  })

/** The reader's verdict on a report. */
const feedbackMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (body: FeedbackBody) => submitFeedback(clientOf(platform.transport), body),
    retry: false,
  })

/** A usage event; it never fails (see `recordKpiEvent`). */
const kpiEventMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (event: KpiEvent) => recordKpiEvent(clientOf(platform.transport), event),
    retry: false,
  })

export const cognitionQueries = { why: whyQuery }

export const cognitionMutations = { ask: askMutation, feedback: feedbackMutation, kpiEvent: kpiEventMutation }
