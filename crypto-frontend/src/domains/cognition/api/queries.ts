import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { FeedbackBody, KpiEvent } from '../model/audit'
import type { ChatTurn } from '../model/turn'
import { askAgent } from './chat-api'
import {
  compileRule,
  deleteSession,
  fetchSessionMessages,
  fetchSessions,
  replayWithout,
  tryRule,
  type ReplayRequest,
} from './session-api'
import { fetchWhyReport, recordKpiEvent, submitFeedback } from './why-api'

const cognitionKeys = {
  all: ['cognition'] as const,
  why: (recordId: number) => [...cognitionKeys.all, 'why', recordId] as const,
  sessions: () => [...cognitionKeys.all, 'sessions'] as const,
  messages: (sessionId: string) => [...cognitionKeys.all, 'messages', sessionId] as const,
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

/**
 * The reader's saved conversations. The server changes the list as turns end, so it is read again after
 * each turn, stop and deletion (see `cognitionQueries.sessionsKey`), not on a timer.
 */
const sessionsQuery = (platform: Platform) =>
  queryOptions({
    queryKey: cognitionKeys.sessions(),
    queryFn: ({ signal }) => fetchSessions(clientOf(platform.transport), signal),
    staleTime: 30_000,
  })

/** A saved conversation's messages: read each time it is opened, since a turn may have added to it. */
const messagesQuery = (platform: Platform, sessionId: string) =>
  queryOptions({
    queryKey: cognitionKeys.messages(sessionId),
    queryFn: ({ signal }) => fetchSessionMessages(clientOf(platform.transport), sessionId, signal),
    staleTime: 0,
    gcTime: 0,
    retry: false,
  })

/** Deletes a saved conversation; resolves whether the server confirmed it. */
const deleteSessionMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (sessionId: string) => deleteSession(clientOf(platform.transport), sessionId),
    retry: false,
  })

interface RuleCompilation {
  symbol: string
  rule: string
  signal: AbortSignal
}

const compileRuleMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ symbol, rule, signal }: RuleCompilation) =>
      compileRule(clientOf(platform.transport), symbol, rule, signal),
    retry: false,
  })

const tryRuleMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ compiled, signal }: { compiled: string; signal: AbortSignal }) =>
      tryRule(clientOf(platform.transport), compiled, signal),
    retry: false,
  })

const replayMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ request, signal }: { request: ReplayRequest; signal: AbortSignal }) =>
      replayWithout(clientOf(platform.transport), request, signal),
    retry: false,
  })

export const cognitionQueries = {
  why: whyQuery,
  sessions: sessionsQuery,
  /** The key of the saved conversations, to read them again. */
  sessionsKey: cognitionKeys.sessions,
  messages: messagesQuery,
}

export const cognitionMutations = {
  ask: askMutation,
  feedback: feedbackMutation,
  kpiEvent: kpiEventMutation,
  deleteSession: deleteSessionMutation,
  compileRule: compileRuleMutation,
  tryRule: tryRuleMutation,
  replay: replayMutation,
}
