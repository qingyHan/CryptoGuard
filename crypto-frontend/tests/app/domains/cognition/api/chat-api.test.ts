import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { askAgent } from '@/domains/cognition/api/chat-api'
import { refusalText, TurnFailure, type ChatTurn } from '@/domains/cognition'
import type { StreamEvent } from '@/domains/cognition/model/stream-protocol'
import { createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { capturedStream, frameOf } from '@test/fixtures/chat-stream'
import { server } from '@test/msw/server'

const SESSION = 'session-test0001'
const STREAM = '/api/cognition/chat/stream'
const CHAT = '/api/cognition/chat'

function setup(fetcher?: typeof fetch, renewal?: Parameters<typeof createSession>[0]['refresh']) {
  const refresh = vi.fn<(signal: AbortSignal) => Promise<{ token: string; subject: number | undefined } | null>>(
    renewal ?? (async () => ({ token: 'fresh-token', subject: 7 })),
  )
  const session = createSession({ refresh, channel: null, locks: null })
  session.signIn('token-1', 7, session.revision())
  return { client: createHttpClient(fetcher === undefined ? { session } : { session, fetch: fetcher }), refresh }
}

function splitTurnBudget(body: unknown) {
  if (typeof body !== 'object' || body === null || !('maxWaitMs' in body)) throw new Error('missing turn budget')
  const { maxWaitMs, ...turn } = body
  if (typeof maxWaitMs !== 'number' || !Number.isInteger(maxWaitMs)) throw new Error('invalid turn budget')
  return { maxWaitMs, turn }
}

function turnOf(overrides: Partial<ChatTurn> = {}): ChatTurn & { events: StreamEvent[] } {
  const events: StreamEvent[] = []
  return {
    sessionId: SESSION,
    requestId: 'request-0001',
    symbol: 'BTC-USDT',
    message: '概述 BTC-USDT',
    signal: new AbortController().signal,
    onEvent: (event) => {
      events.push(event)
    },
    events,
    ...overrides,
  }
}

/** A stream body that sends `chunks` one after another, then ends (or stays open when `open`). */
function streamOf(
  chunks: string[],
  options: { open?: boolean; breakAfter?: boolean } = {},
): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
      if (options.breakAfter === true) controller.error(new TypeError('network reset'))
      else if (options.open !== true) controller.close()
    },
  })
}

const sse = (body: ReadableStream<Uint8Array> | string, status = 200, headers: Record<string, string> = {}): Response =>
  new HttpResponse(body, { status, headers: { 'Content-Type': 'text/event-stream', ...headers } })

/** The minimal good turn: an answer streamed in two parts, then final and done. */
const goodTurn = (): string[] => [
  frameOf('accepted', 1, { sessionId: SESSION, requestId: 'request-0001', mode: 'agent' }),
  frameOf('delta', 2, { text: '结论：' }),
  frameOf('delta', 3, { text: '观望' }),
  frameOf('final', 4, { sessionId: SESSION, grounded: true, evidenceCount: 3, steps: [] }),
  frameOf('done', 5, { sessionId: SESSION }),
]

async function failureOf(promise: Promise<unknown>): Promise<TurnFailure> {
  try {
    await promise
  } catch (error) {
    if (error instanceof TurnFailure) return error
    throw error
  }
  throw new Error('expected the turn to fail')
}

describe('askAgent · the stream', () => {
  it('sends the bearer token, asks for an event stream, and posts the session, request, pair and question [C-C7-57]', async () => {
    let request: Request | undefined
    server.use(
      http.post(STREAM, ({ request: sent }) => {
        request = sent
        return sse(goodTurn().join(''))
      }),
    )
    const { client } = setup()

    await askAgent(client, turnOf())

    expect(request?.headers.get('Authorization')).toBe('Bearer token-1')
    expect(request?.headers.get('Accept')).toBe('text/event-stream')
    const sent: unknown = await request?.json()
    const { maxWaitMs, turn } = splitTurnBudget(sent)
    expect(turn).toEqual({
      sessionId: SESSION,
      requestId: 'request-0001',
      symbol: 'BTC-USDT',
      message: '概述 BTC-USDT',
    })
    expect(maxWaitMs).toBeGreaterThan(0)
    expect(maxWaitMs).toBeLessThanOrEqual(120_000)
  })

  it('reads the captured sidecar turn, telling of each event in order, and answers with its final [C-C7-60]', async () => {
    server.use(http.post(STREAM, () => sse(capturedStream(SESSION))))
    const { client } = setup()
    const turn = turnOf()

    const reply = await askAgent(client, turn)

    expect(turn.events.map((each) => each.sequence)).toEqual(Array.from({ length: 42 }, (_, index) => index + 1))
    expect(turn.events.filter((each) => each.type === 'tool_status')).toHaveLength(24)
    expect(reply.answer).toMatch(/^LLM 推理当前降级（原因：tool_call_budget_exhausted）/)
    expect(reply.correlationId).toBe(`agent-${SESSION}-fc1cc765`)
    expect(reply.steps).toHaveLength(12)
    expect(reply.steps[0]).toMatchObject({ position: 0, number: 1, action: 'query_kline', durationMs: 3935 })
  })

  it('reads frames split anywhere across chunks', async () => {
    const whole = goodTurn().join('')
    const chunks = Array.from({ length: Math.ceil(whole.length / 7) }, (_, index) =>
      whole.slice(index * 7, index * 7 + 7),
    )
    server.use(http.post(STREAM, () => sse(streamOf(chunks))))
    const { client } = setup()

    await expect(askAgent(client, turnOf())).resolves.toMatchObject({ answer: '结论：观望', grounded: true })
  })

  it('stops at a protocol fault, without telling of the faulty event or asking again [C-C7-36] [C-C7-61]', async () => {
    let asked = 0
    server.use(
      http.post(STREAM, () => sse([frameOf('accepted', 1, {}), frameOf('stage', 3, {})].join(''))),
      http.post(CHAT, () => {
        asked += 1
        return HttpResponse.json({ code: 200, data: { answer: 'x' } })
      }),
    )
    const { client } = setup()
    const turn = turnOf()

    const failure = await failureOf(askAgent(client, turn))

    expect(failure).toMatchObject({ kind: 'interrupted', reason: 'sequence_gap' })
    expect(turn.events.map((each) => each.type)).toEqual(['accepted'])
    expect(asked).toBe(0)
  })

  it('refuses a final whose steps are not a list [C-C7-59]', async () => {
    server.use(
      http.post(STREAM, () => sse([frameOf('final', 1, { answer: 'a', steps: {} }), frameOf('done', 2, {})].join(''))),
    )
    const { client } = setup()

    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
      kind: 'interrupted',
      reason: 'invalid_final',
    })
  })

  it('reports the server’s error event as a failed turn with its reason [C-C7-67]', async () => {
    server.use(
      http.post(STREAM, () =>
        sse(
          [
            frameOf('accepted', 1, {}),
            frameOf('failed', 2, { code: 503, reason: 'agent_checkpoint_unavailable' }),
            frameOf('error', 3, { code: 503, reason: 'agent_checkpoint_unavailable' }),
            frameOf('done', 4, { reason: 'failed' }),
          ].join(''),
        ),
      ),
    )
    const { client } = setup()

    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
      kind: 'failed',
      reason: 'agent_checkpoint_unavailable',
    })
  })

  it('does not ask again when the stream ends without done, is empty, or breaks after the first frame [C-C7-66]', async () => {
    let asked = 0
    server.use(
      http.post(CHAT, () => {
        asked += 1
        return HttpResponse.json({ code: 200, data: { answer: 'x' } })
      }),
    )
    const { client } = setup()

    server.use(http.post(STREAM, () => sse(goodTurn().slice(0, 4).join(''))))
    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({ reason: 'missing_done' })
    server.use(http.post(STREAM, () => sse('')))
    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({ reason: 'missing_done' })
    server.use(http.post(STREAM, () => sse(streamOf(goodTurn().slice(0, 1), { breakAfter: true }))))
    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
      kind: 'interrupted',
      reason: 'network',
    })
    expect(asked).toBe(0)
  })

  it('stops when the reader stops, and does not ask again [C-C7-66]', async () => {
    server.use(http.post(STREAM, () => sse(streamOf(goodTurn().slice(0, 1), { open: true }))))
    const { client } = setup()
    const controller = new AbortController()
    const turn = turnOf({ signal: controller.signal })

    const pending = failureOf(askAgent(client, turn))
    await vi.waitFor(() => {
      expect(turn.events).toHaveLength(1)
    })
    controller.abort()

    await expect(pending).resolves.toMatchObject({ kind: 'stopped', reason: 'chat_stream_aborted' })
  })
})

describe('askAgent · refusals and the one fallback', () => {
  it.each([409, 422, 429])('does not ask again after HTTP %i, and says how long to wait [C-C7-65]', async (status) => {
    let asked = 0
    server.use(
      http.post(STREAM, () =>
        HttpResponse.json(
          { code: status, message: '该会话已有研判进行中' },
          { status, headers: { 'Retry-After': '7', 'X-Cognition-Error': 'chat_session_turn_in_progress' } },
        ),
      ),
      http.post(CHAT, () => {
        asked += 1
        return HttpResponse.json({ code: 200, data: { answer: 'x' } })
      }),
    )
    const { client } = setup()

    const failure = await failureOf(askAgent(client, turnOf()))

    expect(failure).toMatchObject({
      kind: 'refused',
      status,
      retryAfterSeconds: 7,
      reason: 'chat_session_turn_in_progress',
      serverMessage: '该会话已有研判进行中',
    })
    expect(asked).toBe(0)
  })

  it('asks once more as JSON, with the same request, when the stream fails with 5xx before any frame [C-C7-35] [C-C7-65] [C-C7-68]', async () => {
    const bodies: unknown[] = []
    server.use(
      http.post(STREAM, async ({ request }) => {
        bodies.push(await request.json())
        return new HttpResponse(null, { status: 503 })
      }),
      http.post(CHAT, async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json({
          code: 200,
          message: 'Success',
          data: {
            sessionId: SESSION,
            answer: '降级回答',
            grounded: null,
            isTemplateFallback: true,
            fallbackReason: 'no_provider',
          },
        })
      }),
    )
    const { client } = setup()

    const reply = await askAgent(client, turnOf())

    expect(bodies).toHaveLength(2)
    const initial = splitTurnBudget(bodies[0])
    const resumed = splitTurnBudget(bodies[1])
    expect(resumed.turn).toEqual(initial.turn)
    expect(initial.maxWaitMs).toBeLessThanOrEqual(120_000)
    expect(resumed.maxWaitMs).toBeGreaterThan(0)
    expect(resumed.maxWaitMs).toBeLessThanOrEqual(initial.maxWaitMs)
    expect(reply).toMatchObject({
      answer: '降级回答',
      grounded: undefined,
      templateFallback: true,
      fallbackReason: 'no_provider',
    })
  })

  it('takes from the envelope whether the JSON answer is a template fallback, and why [FR-37→M92]', async () => {
    server.use(
      http.post(STREAM, () => new HttpResponse(null, { status: 503 })),
      http.post(CHAT, () =>
        HttpResponse.json({
          code: 200,
          message: 'Success',
          source: 'DETERMINISTIC_FALLBACK',
          fallbackReason: 'llm_not_configured',
          data: { sessionId: SESSION, answer: '模板回答', isTemplateFallback: false },
        }),
      ),
    )
    const { client } = setup()

    expect(await askAgent(client, turnOf())).toMatchObject({
      templateFallback: true,
      fallbackReason: 'llm_not_configured',
    })
  })

  it('sends the subject’s kind, alert and evidence with the turn, and nothing of a subject it does not have [FR-02→M101]', async () => {
    const bodies: unknown[] = []
    server.use(
      http.post(STREAM, async ({ request }) => {
        bodies.push(await request.json())
        return new HttpResponse(null, { status: 503 })
      }),
      http.post(CHAT, async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json({ code: 200, message: 'Success', data: { sessionId: SESSION, answer: '回答' } })
      }),
    )
    const { client } = setup()

    await askAgent(
      client,
      turnOf({ context: { kind: 'ALERT', alertId: 'alert-1', evidenceNodeIds: ['kline-SOL-USDT-15'] } }),
    )
    await askAgent(client, turnOf({ context: { kind: 'MARKET', alertId: undefined, evidenceNodeIds: [] } }))

    expect(bodies[0]).toMatchObject({ kind: 'ALERT', alertId: 'alert-1', evidenceNodeIds: ['kline-SOL-USDT-15'] })
    expect(splitTurnBudget(bodies[1]).turn).toEqual(splitTurnBudget(bodies[0]).turn)
    expect(bodies[2]).toMatchObject({ kind: 'MARKET' })
    expect(bodies[2]).not.toHaveProperty('alertId')
    expect(bodies[2]).not.toHaveProperty('evidenceNodeIds')
  })

  it('reports the service unavailable when the JSON fallback fails as well', async () => {
    server.use(
      http.post(STREAM, () => new HttpResponse(null, { status: 503 })),
      http.post(CHAT, () => HttpResponse.json({ code: 503, message: '认知服务暂不可用' }, { status: 503 })),
    )
    const { client } = setup()

    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
      kind: 'unavailable',
      reason: 'server',
    })
  })

  it('limits SSE and its JSON fallback to one 120-second wait', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'performance'] })
    try {
      const fetcher: typeof fetch = async (input, init) => {
        const path = typeof input === 'string' ? input : input instanceof URL ? input.pathname : input.url
        if (path.endsWith(STREAM)) {
          await new Promise<void>((resolve) => setTimeout(resolve, 90_000))
          return new Response(null, { status: 503 })
        }
        const signal = init?.signal
        if (signal === undefined || signal === null || typeof init?.body !== 'string') {
          throw new Error('the fallback requires a signal and body')
        }
        expect(splitTurnBudget(JSON.parse(init.body)).maxWaitMs).toBe(30_000)
        return await new Promise<Response>((_, reject) => {
          signal.addEventListener('abort', () => reject(new DOMException('Turn ended', 'AbortError')), { once: true })
        })
      }
      const { client } = setup(fetcher)
      const pending = failureOf(askAgent(client, turnOf()))
      await vi.advanceTimersByTimeAsync(120_000)
      await expect(pending).resolves.toMatchObject({ kind: 'interrupted', reason: 'chat_stream_timeout' })
    } finally {
      vi.useRealTimers()
    }
  })

  it.each(['SSE', 'JSON'])('discards a late %s success before the deadline timer can run', async (transport) => {
    let now = 1_000
    let sent = 0
    const clock = vi.spyOn(performance, 'now').mockImplementation(() => now)
    try {
      const fetcher: typeof fetch = async (input) => {
        sent += 1
        const path = typeof input === 'string' ? input : input instanceof URL ? input.pathname : input.url
        if (transport === 'JSON' && path.endsWith(STREAM)) {
          return new Response(null, { status: 503 })
        }
        now += 120_001
        return transport === 'SSE'
          ? sse(goodTurn().join(''))
          : HttpResponse.json({ code: 200, data: { sessionId: SESSION, answer: '超过期限的回答' } })
      }
      const { client } = setup(fetcher)

      await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
        kind: 'interrupted',
        reason: 'chat_stream_timeout',
      })
      expect(sent).toBe(transport === 'SSE' ? 1 : 2)
    } finally {
      clock.mockRestore()
    }
  })

  it('reports an explicit server deadline without replaying the request', async () => {
    let fallback = 0
    server.use(
      http.post(
        STREAM,
        () => new HttpResponse(null, { status: 504, headers: { 'X-Cognition-Error': 'cognition_deadline_exceeded' } }),
      ),
      http.post(CHAT, () => {
        fallback += 1
        return HttpResponse.json({ code: 200, data: { answer: 'unexpected replay' } })
      }),
    )
    const { client } = setup()
    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
      kind: 'failed',
      reason: 'cognition_deadline_exceeded',
    })
    expect(fallback).toBe(0)
  })

  it('ends the turn while session renewal is still in progress', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'performance'] })
    try {
      let sent = 0
      const fetcher: typeof fetch = async () => {
        sent += 1
        await new Promise<void>((resolve) => setTimeout(resolve, 119_000))
        return new Response(null, { status: 401 })
      }
      const { client, refresh } = setup(fetcher, async () => {
        await new Promise<void>((resolve) => setTimeout(resolve, 3_000))
        return { token: 'fresh-token', subject: 7 }
      })
      const pending = failureOf(askAgent(client, turnOf()))
      await vi.advanceTimersByTimeAsync(120_000)
      await expect(pending).resolves.toMatchObject({ kind: 'interrupted', reason: 'chat_stream_timeout' })
      expect(refresh).toHaveBeenCalledTimes(1)
      await vi.advanceTimersByTimeAsync(2_000)
      expect(sent).toBe(1)
    } finally {
      vi.useRealTimers()
    }
  })

  it('does not ask again after a network failure before any response [C-C7-66]', async () => {
    let asked = 0
    server.use(
      http.post(STREAM, () => HttpResponse.error()),
      http.post(CHAT, () => {
        asked += 1
        return HttpResponse.json({ code: 200, data: { answer: 'x' } })
      }),
    )
    const { client } = setup()

    await expect(failureOf(askAgent(client, turnOf()))).resolves.toMatchObject({
      kind: 'interrupted',
      reason: 'network',
    })
    expect(asked).toBe(0)
  })

  it('says the sign-in ended when the renewed token is refused as well; nothing ran, nothing is sent again', async () => {
    let streams = 0
    let replies = 0
    server.use(
      http.post(STREAM, () => {
        streams += 1
        return HttpResponse.json({ code: 401, message: 'Unauthorized' }, { status: 401 })
      }),
      http.post(CHAT, () => {
        replies += 1
        return HttpResponse.json({ code: 200, message: 'Success', data: {} })
      }),
    )
    const { client } = setup()

    const failure = await failureOf(askAgent(client, turnOf()))
    expect(failure).toMatchObject({ kind: 'refused', reason: 'unauthorized', status: 401 })
    expect(refusalText(failure)).toBe('登录已失效，请重新登录后再提问')
    expect(streams).toBe(2)
    expect(replies).toBe(0)
  })

  it('renews a refused token once and sends the same turn again: the server had not seen it', async () => {
    const bodies: unknown[] = []
    server.use(
      http.post(STREAM, async ({ request }) => {
        bodies.push(await request.json())
        return bodies.length === 1
          ? HttpResponse.json({ code: 401, message: 'Unauthorized' }, { status: 401 })
          : sse(goodTurn().join(''))
      }),
    )
    const { client, refresh } = setup()

    await expect(askAgent(client, turnOf())).resolves.toMatchObject({ answer: '结论：观望' })
    expect(refresh).toHaveBeenCalledTimes(1)
    const initial = splitTurnBudget(bodies[0])
    const renewed = splitTurnBudget(bodies[1])
    expect(renewed.turn).toEqual(initial.turn)
    expect(renewed.maxWaitMs).toBeGreaterThan(0)
    expect(renewed.maxWaitMs).toBeLessThanOrEqual(initial.maxWaitMs)
  })
})
