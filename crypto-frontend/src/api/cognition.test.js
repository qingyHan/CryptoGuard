import { beforeEach, describe, expect, it, vi } from 'vitest'
import { readFile } from 'node:fs/promises'

const requestMock = vi.hoisted(() => vi.fn())
const devLog = vi.hoisted(() => ({
  devWarn: vi.fn()
}))

vi.mock('@/utils/request', () => ({
  default: requestMock,
  ensureAccessToken: vi.fn().mockResolvedValue(true),
  getAccessToken: () => 'memory-access-token'
}))

vi.mock('@/utils/devLog', () => devLog)

describe('cognition api', () => {
  beforeEach(() => {
    requestMock.mockReset()
    devLog.devWarn.mockReset()
  })

  it('tracks KPI events with client timestamp and JSON string extra normalized', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'alert_action',
      alertId: 42,
      symbol: 'BTC-USDT',
      latencyMs: 120,
      extra: { action: 'ACCEPT' }
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        eventType: 'alert_action',
        alertId: 42,
        symbol: 'BTC-USDT',
        latencyMs: 120,
        extra: JSON.stringify({ action: 'ACCEPT' }),
        clientTs: expect.any(Number)
      })
    })
  })

  it('keeps valid JSON object string KPI extra unchanged', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'agent_chat_response',
      alertId: 'agent:session-1:message-1',
      extra: '{"grounded":true}'
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        extra: '{"grounded":true}'
      })
    })
  })

  it('falls back to empty JSON object for non-object KPI extra payloads', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'paper_trading_signal',
      alertId: 'paper:account-1:BTC-USDT:1m',
      extra: [{ signal: 'BUY' }]
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        extra: '{}'
      })
    })
  })

  it('routes non-object KPI extra normalization diagnostics without exposing payload', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'paper_trading_signal',
      alertId: 'paper:account-1:BTC-USDT:1m',
      extra: [{ signal: 'BUY', secretPayload: 'must-not-log' }]
    })

    expect(devLog.devWarn).toHaveBeenCalledWith('[cognition/kpi/event] normalized extra:', {
      eventType: 'paper_trading_signal',
      reason: 'non_object_json'
    })
    expect(JSON.stringify(devLog.devWarn.mock.calls)).not.toContain('must-not-log')
  })

  it('falls back to empty JSON object for invalid JSON string KPI extra', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'agent_chat_response',
      alertId: 'agent:session-2:message-1',
      extra: '{grounded:true'
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        extra: '{}'
      })
    })
  })

  it('routes invalid JSON string KPI extra diagnostics without exposing payload', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'agent_chat_response',
      alertId: 'agent:session-2:message-1',
      extra: '{grounded:true,secretPayload:"must-not-log"}'
    })

    expect(devLog.devWarn).toHaveBeenCalledWith('[cognition/kpi/event] normalized extra:', {
      eventType: 'agent_chat_response',
      reason: 'invalid_json_string'
    })
    expect(JSON.stringify(devLog.devWarn.mock.calls)).not.toContain('must-not-log')
  })

  it('keeps KPI tracking silent when payload is missing', async () => {
    const { trackKpiEvent } = await import('./cognition')

    await expect(trackKpiEvent(null)).resolves.toBeUndefined()

    expect(requestMock).not.toHaveBeenCalled()
  })

  it('keeps KPI tracking silent when event type is blank', async () => {
    const { trackKpiEvent } = await import('./cognition')

    await expect(
      trackKpiEvent({
        eventType: '   ',
        alertId: 'alert-blank'
      })
    ).resolves.toBeUndefined()

    expect(requestMock).not.toHaveBeenCalled()
  })

  it('preserves zero latency KPI measurements', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'alert_view',
      alertId: 'alert-zero-latency',
      latencyMs: 0,
      extra: { interaction: 'DRAWER_OPEN' }
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        latencyMs: 0
      })
    })
  })

  it('documents passive alert close as a view-duration event instead of feedback', async () => {
    const source = await readFile('src/api/cognition.js', 'utf8')

    expect(source).toContain('alert_view_duration')
    expect(source).toContain('浏览/离开')
  })

  it('keeps KPI tracking failure silent for the user but routes diagnostics through devWarn', async () => {
    const { trackKpiEvent } = await import('./cognition')
    const error = new Error('network down')
    requestMock.mockRejectedValue(error)

    await expect(
      trackKpiEvent({
        eventType: 'evidence_drilldown',
        alertId: 7
      })
    ).resolves.toBeUndefined()

    expect(devLog.devWarn).toHaveBeenCalledWith(
      '[cognition/kpi/event] track failed:',
      'network down'
    )
  })

  it('fetches KPI report with optional paper trading filters', async () => {
    const { getKpiReport } = await import('./cognition')
    requestMock.mockResolvedValue({ data: {} })

    await getKpiReport({
      symbol: 'BTC-USDT',
      decisionQualityOutcomeHorizonMinutes: 30,
      decisionQualityLookbackHours: 72,
      decisionQualityWindowAnchor: 'OUTCOME_EVALUATED_AT_MS',
      paperTradingFeedMode: 'REALTIME',
      paperTradingSignalSource: 'SYSTEM',
      paperTradingStrategyType: 'MANUAL',
      paperTradingInterval: '1m',
      paperTradingAccountId: 'paper-1234567890'
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi',
      method: 'get',
      params: {
        symbol: 'BTC-USDT',
        decisionQualityOutcomeHorizonMinutes: 30,
        decisionQualityLookbackHours: 72,
        decisionQualityWindowAnchor: 'OUTCOME_EVALUATED_AT_MS',
        paperTradingFeedMode: 'REALTIME',
        paperTradingSignalSource: 'SYSTEM',
        paperTradingStrategyType: 'MANUAL',
        paperTradingInterval: '1m',
        paperTradingAccountId: 'paper-1234567890'
      }
    })
  })

  it('parses authenticated ordered SSE frames and returns the final response', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          encoder.encode(
            'event: session\r\ndata: {"version":1,"sequence":1,"event":"session","payload":{"sessionId":"session-1"}}\r\n\r\n' +
              'event: final\n' +
              'data: {"version":1,"sequence":2,"event":"final","payload":{\n' +
              'data: "sessionId":"session-1","answer":"已完成","grounded":true,"evidenceCount":1,"steps":[]}}\n\n'
          )
        )
        controller.enqueue(
          encoder.encode(
            'event: done\ndata: {"version":1,"sequence":3,"event":"done","payload":{}}\n\n'
          )
        )
        controller.close()
      }
    })
    const fetchSpy = vi.fn().mockResolvedValue({ ok: true, body: stream })
    vi.stubGlobal('fetch', fetchSpy)
    const events = []

    const result = await streamChatMessage(
      { sessionId: 'session-1', message: '请诊断', requestId: 'request-0001' },
      { onEvent: (event) => events.push(event) }
    )

    expect(fetchSpy).toHaveBeenCalledWith(
      '/api/cognition/chat/stream',
      expect.objectContaining({
        method: 'POST',
        headers: expect.objectContaining({
          Authorization: 'Bearer memory-access-token',
          Accept: 'text/event-stream'
        })
      })
    )
    expect(events).toEqual(['session', 'final', 'done'])
    expect(result).toMatchObject({ sessionId: 'session-1', content: '已完成', grounded: true })
  })

  it.each([null, [], 'answer', { steps: {} }])(
    'rejects malformed final payload %j and releases the stream',
    async (payload) => {
      const { streamChatMessage } = await import('./cognition')
      const reader = {
        read: vi.fn().mockResolvedValueOnce({
          done: false,
          value: new TextEncoder().encode(
            `event: final\ndata: ${JSON.stringify({ version: 1, sequence: 1, event: 'final', payload })}\n\n`
          )
        }),
        cancel: vi.fn().mockResolvedValue(undefined),
        releaseLock: vi.fn()
      }
      vi.stubGlobal(
        'fetch',
        vi.fn().mockResolvedValue({ ok: true, body: { getReader: () => reader } })
      )
      await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
        streamFallbackAllowed: false
      })
      expect(reader.cancel).toHaveBeenCalledTimes(1)
      expect(reader.releaseLock).toHaveBeenCalledTimes(1)
    }
  )

  it('reassembles ordered answer deltas when final metadata omits the duplicated answer', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          encoder.encode(
            'event: delta\ndata: {"version":1,"sequence":1,"event":"delta","payload":{"text":"证据链"}}\n\n' +
              'event: delta\ndata: {"version":1,"sequence":2,"event":"delta","payload":{"text":"完整"}}\n\n' +
              'event: final\ndata: {"version":1,"sequence":3,"event":"final","payload":{"sessionId":"session-1","grounded":true,"evidenceCount":1,"steps":[]}}\n\n' +
              'event: done\ndata: {"version":1,"sequence":4,"event":"done","payload":{}}\n\n'
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    const result = await streamChatMessage({ message: '请诊断' })

    expect(result).toMatchObject({
      sessionId: 'session-1',
      content: '证据链完整',
      grounded: true,
      evidenceCount: 1
    })
  })

  it('rejects answer deltas after final metadata instead of returning truncated content', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          encoder.encode(
            'event: delta\ndata: {"version":1,"sequence":1,"event":"delta","payload":{"text":"first"}}\n\n' +
              'event: final\ndata: {"version":1,"sequence":2,"event":"final","payload":{"sessionId":"session-1","steps":[]}}\n\n' +
              'event: delta\ndata: {"version":1,"sequence":3,"event":"delta","payload":{"text":"late"}}\n\n' +
              'event: done\ndata: {"version":1,"sequence":4,"event":"done","payload":{}}\n\n'
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'chat_stream_protocol_error:event_after_final',
      streamFallbackAllowed: false
    })
  })

  it('rejects malformed or gapped SSE protocol frames instead of treating them as a completed reply', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const cancel = vi.fn().mockResolvedValue(undefined)
    const reader = {
      read: vi
        .fn()
        .mockResolvedValueOnce({
          done: false,
          value: encoder.encode(
            'event: final\ndata: {"version":1,"sequence":2,"event":"final","payload":{"answer":"bad"}}\n\n'
          )
        })
        .mockImplementation(() => new Promise(() => {})),
      cancel,
      releaseLock: vi.fn()
    }
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({ ok: true, body: { getReader: () => reader } })
    )

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'chat_stream_protocol_error:sequence_gap',
      streamFallbackAllowed: false
    })
    expect(cancel).toHaveBeenCalledWith('chat_stream_protocol_error:sequence_gap')
    expect(reader.releaseLock).toHaveBeenCalled()
  })

  it('ignores duplicate or regressive SSE sequences without replaying their payload', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const events = []
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          encoder.encode(
            'event: session\ndata: {"version":1,"sequence":1,"event":"session","payload":{"sessionId":"session-1"}}\n\n' +
              'event: step\ndata: {"version":1,"sequence":1,"event":"step","payload":{"status":"duplicate"}}\n\n' +
              'event: final\ndata: {"version":1,"sequence":2,"event":"final","payload":{"sessionId":"session-1","answer":"valid"}}\n\n' +
              'event: done\ndata: {"version":1,"sequence":3,"event":"done","payload":{}}\n\n'
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    const response = await streamChatMessage(
      { message: '请诊断' },
      { onEvent: (event) => events.push(event) }
    )

    expect(events).toEqual(['session', 'final', 'done'])
    expect(response).toMatchObject({ sessionId: 'session-1', content: 'valid' })
  })

  it.each(['session', 'final', 'completed', 'done'])(
    'rejects a changed session identity in %s before notifying the conversation',
    async (event) => {
      const { streamChatMessage } = await import('./cognition')
      const onEvent = vi.fn()
      const stream = new ReadableStream({
        start(controller) {
          const frame = {
            version: 1,
            sequence: 1,
            event,
            payload: { sessionId: 'wrong-session', answer: '错误会话结果' }
          }
          controller.enqueue(
            new TextEncoder().encode(`event: ${event}\ndata: ${JSON.stringify(frame)}\n\n`)
          )
          controller.close()
        }
      })
      vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))
      await expect(
        streamChatMessage({ sessionId: 'requested-session', message: '请诊断' }, { onEvent })
      ).rejects.toMatchObject({
        message: 'chat_stream_protocol_error:session_mismatch',
        streamFallbackAllowed: false
      })
      expect(onEvent).not.toHaveBeenCalled()
    }
  )

  it('binds an unspecified session once and rejects a different final identity', async () => {
    const { streamChatMessage } = await import('./cognition')
    const onEvent = vi.fn()
    const stream = new ReadableStream({
      start(controller) {
        const frames = [
          { version: 1, sequence: 1, event: 'session', payload: { sessionId: 'session-first' } },
          {
            version: 1,
            sequence: 2,
            event: 'final',
            payload: { sessionId: 'session-other', answer: '错误结果' }
          }
        ]
        controller.enqueue(
          new TextEncoder().encode(
            frames
              .map((frame) => `event: ${frame.event}\ndata: ${JSON.stringify(frame)}\n\n`)
              .join('')
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))
    await expect(streamChatMessage({ message: '请诊断' }, { onEvent })).rejects.toMatchObject({
      message: 'chat_stream_protocol_error:session_mismatch',
      streamFallbackAllowed: false
    })
    expect(onEvent).toHaveBeenCalledTimes(1)
    expect(onEvent.mock.calls[0][0]).toBe('session')
  })

  it('rejects malformed session identity before notifying the conversation', async () => {
    const { streamChatMessage } = await import('./cognition')
    const onEvent = vi.fn()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          new TextEncoder().encode(
            'event: session\ndata: {"version":1,"sequence":1,"event":"session","payload":{"sessionId":{}}}\n\n'
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))
    await expect(streamChatMessage({ message: '请诊断' }, { onEvent })).rejects.toMatchObject({
      message: 'chat_stream_protocol_error:invalid_session',
      streamFallbackAllowed: false
    })
    expect(onEvent).not.toHaveBeenCalled()
  })

  it('rejects non-comment malformed frames and does not permit JSON fallback', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(encoder.encode('event: step\n\n'))
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'chat_stream_protocol_error:invalid_frame',
      streamFallbackAllowed: false
    })
  })

  it('does not bypass stream admission or request conflicts through JSON fallback', async () => {
    const { streamChatMessage } = await import('./cognition')
    for (const status of [409, 422, 429]) {
      vi.stubGlobal(
        'fetch',
        vi.fn().mockResolvedValue({
          ok: false,
          status,
          body: null,
          headers: { get: (name) => (name === 'Retry-After' ? '17' : null) }
        })
      )

      await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
        message: `chat_stream_failed:${status}`,
        streamFallbackAllowed: false,
        retryAfter: '17'
      })
    }
  })

  it('allows JSON fallback for a pre-frame upstream service failure', async () => {
    const { streamChatMessage } = await import('./cognition')
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValue({ ok: false, status: 503, body: null, headers: { get: () => null } })
    )

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'chat_stream_failed:503',
      streamFallbackAllowed: true
    })
  })

  it('does not retry an ambiguous network failure through JSON fallback', async () => {
    const { streamChatMessage } = await import('./cognition')
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('network unavailable')))

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'network unavailable',
      streamFallbackAllowed: false
    })
  })

  it('does not retry when an accepted response resets before its first frame', async () => {
    const { streamChatMessage } = await import('./cognition')
    const cancel = vi.fn().mockResolvedValue(undefined)
    const reader = {
      read: vi.fn().mockRejectedValue(new TypeError('terminated')),
      cancel,
      releaseLock: vi.fn()
    }
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({ ok: true, body: { getReader: () => reader } })
    )

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'terminated',
      streamFallbackAllowed: false
    })
    expect(cancel).toHaveBeenCalledWith('terminated')
  })

  it('does not allow fallback when an explicitly aborted stream has no frames', async () => {
    const { streamChatMessage } = await import('./cognition')
    const aborted = new DOMException('aborted', 'AbortError')
    const reader = {
      read: vi.fn().mockRejectedValue(aborted),
      cancel: vi.fn().mockResolvedValue(undefined),
      releaseLock: vi.fn()
    }
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({ ok: true, body: { getReader: () => reader } })
    )

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      name: 'AbortError',
      streamFallbackAllowed: false
    })
  })

  it('does not retry when the HTTP 200 stream closes before its first frame', async () => {
    const { streamChatMessage } = await import('./cognition')
    const stream = new ReadableStream({
      start(controller) {
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'chat_stream_protocol_error:missing_done',
      streamFallbackAllowed: false
    })
  })

  it('rejects a stream closed before its required done terminal event', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          encoder.encode(
            'event: final\ndata: {"version":1,"sequence":1,"event":"final","payload":{"sessionId":"session-1","answer":"partial"}}\n\n'
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toThrow(
      'chat_stream_protocol_error:missing_done'
    )
  })

  it('surfaces server stream errors after a valid terminal sequence', async () => {
    const { streamChatMessage } = await import('./cognition')
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(
          encoder.encode(
            'event: error\ndata: {"version":1,"sequence":1,"event":"error","payload":{"reason":"chat_turn_in_progress"}}\n\n' +
              'event: done\ndata: {"version":1,"sequence":2,"event":"done","payload":{}}\n\n'
          )
        )
        controller.close()
      }
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, body: stream }))

    await expect(streamChatMessage({ message: '请诊断' })).rejects.toMatchObject({
      message: 'chat_stream_error:chat_turn_in_progress',
      streamError: { reason: 'chat_turn_in_progress' }
    })
  })

  it('normalizes agent grounding metadata from chat responses', async () => {
    const { sendChatMessage } = await import('./cognition')
    requestMock.mockResolvedValue({
      data: {
        sessionId: 'session-1',
        answer: '基于项目证据的回答',
        grounded: true,
        evidenceCount: 2,
        dataMissingReason: null,
        isTemplateFallback: false,
        fallbackReason: null,
        steps: [
          {
            stepIndex: 0,
            latencyMs: 12,
            thought: '读取项目数据',
            actionName: 'query_kline',
            actionInput: { symbol: 'BTC-USDT' },
            observation: { count: 1 }
          }
        ]
      }
    })

    const result = await sendChatMessage({
      sessionId: '',
      symbol: 'BTC-USDT',
      message: '现在可以买吗'
    })

    expect(result).toMatchObject({
      sessionId: 'session-1',
      sender: 'agent',
      content: '基于项目证据的回答',
      grounded: true,
      evidenceCount: 2,
      dataMissingReason: null
    })
    expect(result.steps[0]).toMatchObject({
      action: 'query_kline',
      observation: '{"count":1}'
    })
  })
})
