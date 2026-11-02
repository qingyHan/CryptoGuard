/** The saved conversations, and the two local commands: a rule tried on recent candles, and the replay. */
import type { HttpClient } from '@/shared/lib/http'

import { COMMAND_LIMITS, type ChatSession, type Replay, type RuleTrial, type StoredMessage } from '../model/session'
import { chatSessionsOf, compiledRuleOf, deletionOf, replayOf, ruleTrialOf, storedMessagesOf } from './dto'
import { cognitionEndpoints } from './endpoints'

/** Compiling asks the model, and trying the rule reads candles: both take longer than a plain read. */
const COMMAND_TIMEOUT_MS = 60_000
/** The backend refuses a longer compiled rule (CepDryRunRequest). */
const COMPILED_LIMIT = 64_000

export function fetchSessions(http: HttpClient, signal: AbortSignal): Promise<ChatSession[]> {
  return http.send(cognitionEndpoints.sessions, { signal, parse: chatSessionsOf })
}

export function fetchSessionMessages(
  http: HttpClient,
  sessionId: string,
  signal: AbortSignal,
): Promise<StoredMessage[]> {
  return http.send(cognitionEndpoints.sessionMessages, { params: { sessionId }, signal, parse: storedMessagesOf })
}

/** Whether the server deleted the conversation; false when it answered without confirming. */
export async function deleteSession(http: HttpClient, sessionId: string): Promise<boolean> {
  const answer = await http.send(cognitionEndpoints.deleteSession, { params: { sessionId }, parse: deletionOf })
  return answer.deleted && answer.sessionId === sessionId
}

/** Refuses what the backend would refuse, before anything is sent (the promise rejects with a RangeError). */
function within(value: string, limit: number, what: string): string {
  const trimmed = value.trim()
  if (trimmed === '' || trimmed.length > limit)
    throw new RangeError(`The ${what} must be 1–${String(limit)} characters.`)
  return trimmed
}

export async function compileRule(
  http: HttpClient,
  symbol: string,
  rule: string,
  signal: AbortSignal,
): Promise<string> {
  return http.send(cognitionEndpoints.cepCompile, {
    body: { symbol: within(symbol, COMMAND_LIMITS.symbol, 'pair'), rule: within(rule, COMMAND_LIMITS.rule, 'rule') },
    signal,
    timeoutMs: COMMAND_TIMEOUT_MS,
    parse: compiledRuleOf,
  })
}

export async function tryRule(http: HttpClient, compiledRuleJson: string, signal: AbortSignal): Promise<RuleTrial> {
  return http.send(cognitionEndpoints.cepDryRun, {
    body: { compiledRuleJson: within(compiledRuleJson, COMPILED_LIMIT, 'compiled rule') },
    signal,
    timeoutMs: COMMAND_TIMEOUT_MS,
    parse: ruleTrialOf,
  })
}

export interface ReplayRequest {
  symbol: string
  /** UTC wall-clock text, as the backend reads it. */
  targetTime: string
  txHash: string
}

export async function replayWithout(http: HttpClient, request: ReplayRequest, signal: AbortSignal): Promise<Replay> {
  return http.send(cognitionEndpoints.sandboxReplay, {
    body: {
      symbol: within(request.symbol, COMMAND_LIMITS.symbol, 'pair'),
      targetTime: within(request.targetTime, COMMAND_LIMITS.time, 'time'),
      excludeWhaleTxHash: within(request.txHash, COMMAND_LIMITS.txHash, 'transaction hash'),
    },
    signal,
    timeoutMs: COMMAND_TIMEOUT_MS,
    parse: replayOf,
  })
}
