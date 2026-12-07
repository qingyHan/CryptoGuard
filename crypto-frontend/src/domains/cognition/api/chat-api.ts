/**
 * One turn of the investigation. It is read as server-sent events; only when the stream could not start
 * because the service failed (HTTP 5xx before any frame) is the same request — same request id — sent
 * once more as a JSON reply. Once the server answered with a stream it may have claimed and started the
 * turn, so nothing after that is retried: a replay could run the turn twice or be refused as a conflict.
 */
import { ApiError, type HttpClient, type ResponseOrigin } from '@/shared/lib/http'

import type { AgentReply } from '../model/reply'
import {
  advance,
  conclude,
  eventOf,
  ProtocolError,
  splitFrames,
  streamStart,
  StreamFaultError,
  type StreamState,
} from '../model/stream-protocol'
import { TURN_DEADLINE_EXCEEDED, TurnFailure, type ChatTurn } from '../model/turn'
import { agentReplyOf } from './dto'
import { cognitionEndpoints } from './endpoints'

/** A turn as the backend's chat request takes it: the subject's kind, alert and evidence only when there is one (FR-02). */
function bodyOf(turn: ChatTurn, remainingMs: () => number): Readonly<Record<string, unknown>> {
  const { context } = turn
  return {
    sessionId: turn.sessionId,
    symbol: turn.symbol,
    message: turn.message,
    requestId: turn.requestId,
    get maxWaitMs() {
      return remainingMs()
    },
    ...(context === undefined
      ? {}
      : {
          kind: context.kind,
          ...(context.alertId === undefined ? {} : { alertId: context.alertId }),
          ...(context.evidenceNodeIds.length === 0 ? {} : { evidenceNodeIds: context.evidenceNodeIds }),
        }),
  }
}

/** The whole turn, stream included, ends after this long. */
const TURN_TIMEOUT_MS = 120_000

const textOf = (value: string | null): string | undefined => (value === null || value === '' ? undefined : value)

/** `Retry-After` in seconds (the backend sends seconds, never a date). */
function retryAfterOf(response: Response): number | undefined {
  const value = Number(response.headers.get('Retry-After'))
  return Number.isFinite(value) && value > 0 ? value : undefined
}

/** The backend's message in a JSON error body, if it has one. */
async function serverMessageOf(response: Response): Promise<string | undefined> {
  try {
    const body: unknown = JSON.parse(await response.text())
    return typeof body === 'object' && body !== null && 'message' in body && typeof body.message === 'string'
      ? body.message
      : undefined
  } catch {
    return undefined
  }
}

/** Both transports share the caller's cancellation and the same monotonic deadline. */
function turnSignal(signal: AbortSignal) {
  const controller = new AbortController()
  const deadline = performance.now() + TURN_TIMEOUT_MS
  const remainingMs = (): number => Math.max(0, Math.ceil(deadline - performance.now()))
  const timer = setTimeout(() => {
    controller.abort()
  }, TURN_TIMEOUT_MS)
  const follow = (): void => {
    controller.abort()
  }
  if (signal.aborted) controller.abort()
  signal.addEventListener('abort', follow)
  return {
    signal: controller.signal,
    remainingMs,
    release: () => {
      clearTimeout(timer)
      signal.removeEventListener('abort', follow)
    },
  }
}

/** Reads the stream to its end, telling `onEvent` of each event; resolves with the final payload. */
async function readStream(
  body: ReadableStream<Uint8Array>,
  turn: ChatTurn,
  ended: () => string | undefined,
): Promise<{ final: Readonly<Record<string, unknown>>; answer: string }> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let state: StreamState = streamStart(turn.sessionId)
  let buffer = ''
  const take = (frame: string): void => {
    const event = eventOf(frame)
    if (event === undefined) return
    const step = advance(state, event)
    state = step.state
    if (step.notify) turn.onEvent(event)
  }
  // One chunk after another: each read waits for the previous one's frames to be checked.
  const pump = async (): Promise<void> => {
    const chunk = await reader.read()
    if (chunk.done) return
    const split = splitFrames(buffer + decoder.decode(chunk.value, { stream: true }))
    buffer = split.rest
    for (const frame of split.frames) take(frame)
    await pump()
  }
  try {
    await pump()
    const tail = buffer + decoder.decode()
    if (tail.trim() !== '') take(tail)
    return conclude(state)
  } catch (error) {
    await reader.cancel(ended() ?? (error instanceof Error ? error.message : 'chat_stream_failed')).catch(() => {
      // The stream is gone already; nothing else to release.
    })
    throw error
  } finally {
    reader.releaseLock()
  }
}

/** The turn as a stream; a TurnFailure says why it has no answer, and whether a JSON retry is safe. */
async function streamTurn(
  http: HttpClient,
  turn: ChatTurn,
  limit: ReturnType<typeof turnSignal>,
): Promise<AgentReply | 'retry-as-json'> {
  const ended = (): string | undefined =>
    turn.signal.aborted ? 'chat_stream_aborted' : limit.remainingMs() === 0 ? 'chat_stream_timeout' : undefined
  let response: Response
  try {
    response = await http.open(cognitionEndpoints.chatStream, {
      body: bodyOf(turn, limit.remainingMs),
      signal: limit.signal,
      accept: 'text/event-stream',
    })
  } catch (error) {
    const reason = ended()
    if (reason === 'chat_stream_aborted') throw new TurnFailure({ kind: 'stopped', reason }, { cause: error })
    // The authentication layer refused it, renewed token and all: nothing ran, the session is over.
    if (error instanceof ApiError && error.kind === 'unauthorized') {
      throw new TurnFailure({ kind: 'refused', reason: 'unauthorized', status: 401 }, { cause: error })
    }
    // Never answered: the request may or may not have reached the server, so it is not sent again.
    throw new TurnFailure(
      {
        kind: 'interrupted',
        reason: reason ?? 'network',
      },
      { cause: error },
    )
  }

  if (!response.ok) {
    const reason = textOf(response.headers.get('X-Cognition-Error')) ?? `http_${String(response.status)}`
    const retryAfterSeconds = retryAfterOf(response)
    const serverMessage = await serverMessageOf(response)
    if (reason === TURN_DEADLINE_EXCEEDED) throw new TurnFailure({ kind: 'failed', reason })
    if (response.status >= 500) return 'retry-as-json'
    throw new TurnFailure({ kind: 'refused', reason, status: response.status, retryAfterSeconds, serverMessage })
  }
  if (response.body === null) throw new TurnFailure({ kind: 'interrupted', reason: 'missing_done' })

  try {
    const { final, answer } = await readStream(response.body, turn, ended)
    return agentReplyOf(final, answer)
  } catch (error) {
    const reason = ended()
    if (reason === 'chat_stream_aborted') throw new TurnFailure({ kind: 'stopped', reason }, { cause: error })
    if (error instanceof StreamFaultError) {
      throw new TurnFailure({ kind: 'failed', reason: error.fault.reason }, { cause: error })
    }
    const cause =
      error instanceof ProtocolError ? error.reason : error instanceof TypeError ? 'invalid_final' : 'network'
    throw new TurnFailure({ kind: 'interrupted', reason: reason ?? cause }, { cause: error })
  }
}

/** The answer as the envelope describes it: a fallback and its reason when it names one, else as the answer said. */
function withOrigin(reply: AgentReply, origin: ResponseOrigin): AgentReply {
  if (origin.source === 'DETERMINISTIC_FALLBACK')
    return { ...reply, templateFallback: true, fallbackReason: origin.fallbackReason }
  if (origin.source === 'SIDECAR') return { ...reply, templateFallback: false, fallbackReason: undefined }
  return reply
}

function requireTurnTime(turn: ChatTurn, limit: ReturnType<typeof turnSignal>, cause?: unknown): number {
  if (turn.signal.aborted) throw new TurnFailure({ kind: 'stopped', reason: 'chat_stream_aborted' }, { cause })
  const remainingMs = limit.remainingMs()
  if (remainingMs === 0) throw new TurnFailure({ kind: 'interrupted', reason: 'chat_stream_timeout' }, { cause })
  return remainingMs
}

/** One turn of the investigation: streamed, or once as JSON when the stream could not start (5xx). */
export async function askAgent(http: HttpClient, turn: ChatTurn): Promise<AgentReply> {
  const limit = turnSignal(turn.signal)
  try {
    const streamed = await streamTurn(http, turn, limit)
    // A queued reply can resume before a delayed timer callback.
    const maxWaitMs = requireTurnTime(turn, limit)
    if (streamed !== 'retry-as-json') return streamed
    let reply: AgentReply
    try {
      reply = await http.send(cognitionEndpoints.chat, {
        body: bodyOf(turn, limit.remainingMs),
        signal: limit.signal,
        timeoutMs: maxWaitMs,
        // The JSON envelope carries the fallback source (FR-37).
        parse: (data, origin) => withOrigin(agentReplyOf(data), origin),
      })
    } catch (error) {
      requireTurnTime(turn, limit, error)
      if (error instanceof ApiError && error.status === 504 && error.serverMessage === TURN_DEADLINE_EXCEEDED) {
        throw new TurnFailure({ kind: 'failed', reason: TURN_DEADLINE_EXCEEDED }, { cause: error })
      }
      throw new TurnFailure(
        {
          kind: 'unavailable',
          reason: error instanceof ApiError ? error.kind : 'network',
          serverMessage: error instanceof ApiError ? error.serverMessage : undefined,
        },
        { cause: error },
      )
    }
    requireTurnTime(turn, limit)
    return reply
  } finally {
    limit.release()
  }
}
