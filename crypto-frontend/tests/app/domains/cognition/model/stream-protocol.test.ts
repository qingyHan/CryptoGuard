import { describe, expect, it } from 'vitest'

import {
  advance,
  conclude,
  eventOf,
  ProtocolError,
  splitFrames,
  streamStart,
  StreamFaultError,
  type StreamEvent,
  type StreamState,
} from '@/domains/cognition/model/stream-protocol'
import { frameOf } from '@test/fixtures/chat-stream'

const SESSION = 'session-1234abcd'

const event = (type: StreamEvent['type'], sequence: number, payload: Record<string, unknown> = {}): StreamEvent => ({
  type,
  sequence,
  payload,
})

/** The reason `run` throws a ProtocolError with. */
function reasonOf(run: () => unknown): string {
  try {
    run()
  } catch (error) {
    if (error instanceof ProtocolError) return error.reason
    throw error
  }
  throw new Error('expected a protocol error')
}

/** Feeds `events` from the start, returning the final state. */
const fed = (events: StreamEvent[]): StreamState =>
  events.reduce((state, each) => advance(state, each).state, streamStart(SESSION))

describe('stream frames', () => {
  it('splits on blank lines, keeps the incomplete rest, and reads \\r\\n and multi-line data [C-C7-58]', () => {
    const split = splitFrames('event: stage\r\ndata: {"version":1,\r\n\r\nevent: st')
    expect(split.rest).toBe('event: st')
    expect(split.frames).toEqual(['event: stage\ndata: {"version":1,'])

    const multiLine = 'event: delta\ndata: {"version":1,"sequence":2,\ndata: "event":"delta","payload":{"text":"a"}}'
    expect(eventOf(multiLine)).toEqual(event('delta', 2, { text: 'a' }))
  })

  it('ignores comment frames such as the heartbeat', () => {
    expect(eventOf(': heartbeat')).toBeUndefined()
  })

  it('refuses a frame without data, an unknown event and a sequence of 0 [C-C7-64] [C-C7-80]', () => {
    expect(reasonOf(() => eventOf('event: delta'))).toBe('invalid_frame')
    expect(reasonOf(() => eventOf(frameOf('surprise', 1, {})))).toBe('unsupported_event')
    expect(reasonOf(() => eventOf(frameOf('delta', 0, { text: '' })))).toBe('invalid_envelope')
    expect(reasonOf(() => eventOf('event: delta\ndata: not json'))).toBe('invalid_frame')
    expect(reasonOf(() => eventOf('event: stage\n' + frameOf('step', 1, {}).split('\n')[1]))).toBe('invalid_envelope')
  })

  it('refuses a final event whose payload is not an object [C-C7-59]', () => {
    expect(reasonOf(() => eventOf(frameOf('final', 1, 'answer')))).toBe('invalid_final')
  })
})

describe('stream rules', () => {
  it('drops a repeated or older sequence silently, and refuses a gap [C-C7-61]', () => {
    const state = fed([event('accepted', 1), event('stage', 2)])
    expect(advance(state, event('stage', 2))).toEqual({ state, notify: false })
    expect(advance(state, event('accepted', 1)).notify).toBe(false)
    expect(reasonOf(() => advance(state, event('step', 4)))).toBe('sequence_gap')
  })

  it('reassembles the answer from deltas and refuses a delta after final [C-C7-60]', () => {
    const state = fed([event('delta', 1, { text: '结论' }), event('delta', 2, { text: '：观望' })])
    expect(state.answer).toBe('结论：观望')
    const finished = advance(state, event('final', 3, {})).state
    expect(reasonOf(() => advance(finished, event('delta', 4, { text: '又' })))).toBe('event_after_final')
    expect(advance(finished, event('completed', 4)).notify).toBe(true)
    expect(reasonOf(() => advance(state, event('delta', 3, { text: 1 })))).toBe('invalid_delta')
  })

  it('refuses any event after done', () => {
    const done = fed([event('error', 1, { reason: 'x' }), event('done', 2)])
    expect(reasonOf(() => advance(done, event('stage', 3)))).toBe('event_after_done')
  })

  it('refuses a binding event for another session, before anyone is told of it [C-C7-62]', () => {
    for (const type of ['session', 'final', 'completed', 'done'] as const) {
      expect(reasonOf(() => advance(streamStart(SESSION), event(type, 1, { sessionId: 'session-other00' })))).toBe(
        'session_mismatch',
      )
    }
    expect(advance(streamStart(SESSION), event('final', 1, { answer: 'a' })).notify).toBe(true)
  })

  it('refuses a session id with spaces around it, an empty one, or one that is not text [C-C7-63]', () => {
    expect(reasonOf(() => advance(streamStart(SESSION), event('session', 1, { sessionId: ` ${SESSION}` })))).toBe(
      'invalid_session',
    )
    expect(reasonOf(() => advance(streamStart(SESSION), event('session', 1, { sessionId: '' })))).toBe(
      'invalid_session',
    )
    expect(reasonOf(() => advance(streamStart(SESSION), event('done', 1, { sessionId: 7 })))).toBe('invalid_session')
    expect(reasonOf(() => advance(streamStart(SESSION), event('session', 1, {})))).toBe('invalid_session')
  })

  it('ends with the final payload and the streamed answer', () => {
    const state = fed([
      event('delta', 1, { text: '答' }),
      event('final', 2, { sessionId: SESSION, mode: 'agent' }),
      event('done', 3, { sessionId: SESSION }),
    ])
    expect(conclude(state)).toEqual({ final: { sessionId: SESSION, mode: 'agent' }, answer: '答' })
  })

  it('needs done, then final; an error event ends the turn with its reason [C-C7-67]', () => {
    expect(reasonOf(() => conclude(fed([event('final', 1, {})])))).toBe('missing_done')
    expect(reasonOf(() => conclude(fed([event('done', 1)])))).toBe('missing_final')

    const failed = fed([
      event('failed', 1, { code: 409, reason: 'chat_session_invalidated' }),
      event('error', 2, { code: 409, reason: 'chat_session_invalidated' }),
      event('done', 3, { reason: 'invalidated' }),
    ])
    expect(() => conclude(failed)).toThrow(StreamFaultError)
    expect(() => conclude(failed)).toThrow('chat_stream_error:chat_session_invalidated')
    expect(() => conclude(fed([event('error', 1, {}), event('done', 2)]))).toThrow(
      'chat_stream_error:agent_stream_unavailable',
    )
  })
})
