/**
 * The investigation stream (`POST /cognition/chat/stream`, protocol v1) as pure rules: how the bytes
 * split into frames, what a frame must hold, and which event may follow which. The reader in api/ feeds
 * frames through `advance` and ends with `conclude`; any rule broken stops the stream with its reason.
 *
 * A frame is `event: <type>\ndata: <JSON>\n\n`; the JSON is `{version: 1, sequence, event, payload}`
 * with `sequence` counting up from 1. Lines starting with `:` are comments (the server's heartbeat).
 */

/** Every event the server sends; any other is a protocol failure. */
const STREAM_EVENTS = [
  'accepted',
  'session',
  'stage',
  'step',
  'tool_status',
  'evidence',
  'delta',
  'final',
  'completed',
  'failed',
  'cancelled',
  'error',
  'done',
] as const

export type StreamEventType = (typeof STREAM_EVENTS)[number]

export type Payload = Readonly<Record<string, unknown>>

export interface StreamEvent {
  type: StreamEventType
  sequence: number
  payload: Payload
}

/** Why a stream was refused, in the protocol's own words. */
export type ProtocolReason =
  | 'invalid_frame'
  | 'invalid_envelope'
  | 'unsupported_event'
  | 'sequence_gap'
  | 'event_after_done'
  | 'event_after_final'
  | 'invalid_session'
  | 'session_mismatch'
  | 'invalid_delta'
  | 'invalid_final'
  | 'missing_done'
  | 'missing_final'

export class ProtocolError extends Error {
  readonly reason: ProtocolReason

  constructor(reason: ProtocolReason) {
    super(`The investigation stream broke its protocol: ${reason}.`)
    this.name = 'ProtocolError'
    this.reason = reason
  }
}

/** The `error` event's report: the server ended the turn without an answer. */
export interface StreamFault {
  code: number | undefined
  reason: string
}

/** The server ended the turn with an `error` event; the turn has no answer. */
export class StreamFaultError extends Error {
  readonly fault: StreamFault

  constructor(fault: StreamFault) {
    super(`chat_stream_error:${fault.reason}`)
    this.name = 'StreamFaultError'
    this.fault = fault
  }
}

const isRecord = (value: unknown): value is Payload =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

const isEventType = (value: string): value is StreamEventType => (STREAM_EVENTS as readonly string[]).includes(value)

/** Complete frames at the front of `buffer`, and the incomplete rest to keep for the next chunk. */
export function splitFrames(buffer: string): { frames: string[]; rest: string } {
  const text = buffer.replaceAll('\r', '')
  const parts = text.split('\n\n')
  const rest = parts.pop() ?? ''
  return { frames: parts, rest }
}

/** The event a frame carries, or undefined for a frame of comments and blank lines only. */
export function eventOf(frame: string): StreamEvent | undefined {
  const lines = frame.split('\n').filter((line) => line !== '' && !line.startsWith(':'))
  if (lines.length === 0) return undefined
  const data = lines.filter((line) => line.startsWith('data:')).map((line) => line.slice(5).replace(/^ /, ''))
  if (data.length === 0) throw new ProtocolError('invalid_frame')
  const named = lines
    .find((line) => line.startsWith('event:'))
    ?.slice(6)
    .trim()

  let envelope: unknown
  try {
    envelope = JSON.parse(data.join('\n'))
  } catch {
    throw new ProtocolError('invalid_frame')
  }
  if (!isRecord(envelope)) throw new ProtocolError('invalid_envelope')
  const { version, sequence, event, payload } = envelope
  if (typeof event !== 'string' || !isEventType(event)) {
    throw new ProtocolError(typeof event === 'string' ? 'unsupported_event' : 'invalid_envelope')
  }
  if (named !== undefined && named !== event) throw new ProtocolError('invalid_envelope')
  if (version !== 1 || typeof sequence !== 'number' || !Number.isSafeInteger(sequence) || sequence < 1) {
    throw new ProtocolError('invalid_envelope')
  }
  if (!isRecord(payload)) throw new ProtocolError(event === 'final' ? 'invalid_final' : 'invalid_envelope')
  return { type: event, sequence, payload }
}

export interface StreamState {
  /** The highest sequence accepted so far (0 before the first). */
  lastSequence: number
  /** The session the stream is bound to: the one the request named. */
  sessionId: string
  /** The answer as received through `delta` events. */
  answer: string
  /** The `final` event's payload, once it came. */
  final: Payload | undefined
  fault: StreamFault | undefined
  done: boolean
}

export const streamStart = (sessionId: string): StreamState => ({
  lastSequence: 0,
  sessionId,
  answer: '',
  final: undefined,
  fault: undefined,
  done: false,
})

/** Events that may carry the session, and must then name the bound one. */
const BINDING: ReadonlySet<StreamEventType> = new Set(['session', 'final', 'completed', 'done'])
/** Events allowed after `final`. */
const AFTER_FINAL: ReadonlySet<StreamEventType> = new Set(['completed', 'done'])

function checkSession(state: StreamState, event: StreamEvent): void {
  if (!BINDING.has(event.type)) return
  const sessionId = event.payload['sessionId']
  if (sessionId === undefined && event.type !== 'session') return
  if (typeof sessionId !== 'string' || sessionId === '' || sessionId.trim() !== sessionId) {
    throw new ProtocolError('invalid_session')
  }
  if (sessionId !== state.sessionId) throw new ProtocolError('session_mismatch')
}

/**
 * The state after `event`, and whether the event is news (`notify`). A repeated or older sequence is
 * dropped silently; every other broken rule throws ProtocolError before anyone is told of the event.
 */
export function advance(state: StreamState, event: StreamEvent): { state: StreamState; notify: boolean } {
  if (event.sequence <= state.lastSequence) return { state, notify: false }
  if (event.sequence !== state.lastSequence + 1) throw new ProtocolError('sequence_gap')
  if (state.done) throw new ProtocolError('event_after_done')
  if (state.final !== undefined && !AFTER_FINAL.has(event.type)) throw new ProtocolError('event_after_final')
  checkSession(state, event)

  const next: StreamState = { ...state, lastSequence: event.sequence }
  switch (event.type) {
    case 'delta': {
      const text = event.payload['text']
      if (typeof text !== 'string') throw new ProtocolError('invalid_delta')
      next.answer = state.answer + text
      break
    }
    case 'final':
      next.final = event.payload
      break
    case 'error': {
      const code = event.payload['code']
      const reason = event.payload['reason']
      next.fault = {
        code: typeof code === 'number' ? code : undefined,
        reason: typeof reason === 'string' && reason !== '' ? reason : 'agent_stream_unavailable',
      }
      break
    }
    case 'done':
      next.done = true
      break
    case 'accepted':
    case 'session':
    case 'stage':
    case 'step':
    case 'tool_status':
    case 'evidence':
    case 'completed':
    case 'failed':
    case 'cancelled':
      break
  }
  return { state: next, notify: true }
}

/** The turn's outcome once the stream ended: its final payload and the streamed answer. */
export function conclude(state: StreamState): { final: Payload; answer: string } {
  if (!state.done) throw new ProtocolError('missing_done')
  if (state.fault !== undefined) throw new StreamFaultError(state.fault)
  if (state.final === undefined) throw new ProtocolError('missing_final')
  return { final: state.final, answer: state.answer }
}
