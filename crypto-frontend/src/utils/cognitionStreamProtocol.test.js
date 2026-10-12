import { describe, expect, it } from 'vitest'
import { parseCognitionSseFrame } from './cognitionStreamProtocol'

describe('cognition SSE protocol parser', () => {
  it.each([undefined, null, '', '   ', ' session-1 ', 42, {}, []])(
    'rejects an invalid acknowledged session ID: %s',
    (sessionId) => {
      const envelope = { version: 1, sequence: 1, event: 'session', payload: { sessionId } }
      expect(() =>
        parseCognitionSseFrame(`event: session\ndata: ${JSON.stringify(envelope)}`)
      ).toThrow('chat_stream_protocol_error:invalid_session')
    }
  )

  it('retains the server session identifier without coercion', () => {
    const envelope = {
      version: 1,
      sequence: 1,
      event: 'session',
      payload: { sessionId: 'session-1' }
    }
    expect(parseCognitionSseFrame(`event: session\ndata: ${JSON.stringify(envelope)}`)).toEqual({
      event: 'session',
      envelope
    })
  })

  it('parses multiline data and ignores comment-only frames', () => {
    expect(parseCognitionSseFrame(': keep-alive\n\n')).toBeNull()
    expect(
      parseCognitionSseFrame(
        'event: final\ndata: {"version":1,\ndata: "sequence":2,"event":"final"}\n'
      )
    ).toMatchObject({
      event: 'final',
      envelope: { version: 1, sequence: 2, event: 'final' }
    })
  })

  it.each([
    ['event: unknown\ndata: {}', 'unsupported_event'],
    ['event: final\ndata: {"version":1,"sequence":0,"event":"final"}', 'invalid_envelope'],
    ['event: final\n', 'invalid_frame']
  ])('rejects malformed frame: %s', (frame, reason) => {
    expect(() => parseCognitionSseFrame(frame)).toThrow(`chat_stream_protocol_error:${reason}`)
  })
})
