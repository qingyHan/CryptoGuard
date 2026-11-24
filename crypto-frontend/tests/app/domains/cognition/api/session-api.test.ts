import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { recordKpiEvent } from '@/domains/cognition/api/why-api'
import {
  compileRule,
  deleteSession,
  fetchSessionMessages,
  fetchSessions,
  replayWithout,
  tryRule,
} from '@/domains/cognition/api/session-api'
import { ApiError } from '@/shared/lib/errors'
import { createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { server } from '@test/msw/server'
import { COMPILED_CEP_RULE } from '@test/fixtures/cep'

function clientOf() {
  const session = createSession({
    refresh: vi.fn<(signal: AbortSignal) => Promise<null>>(async () => null),
    channel: null,
    locks: null,
  })
  session.signIn('token-1', 7, session.revision())
  return createHttpClient({ session })
}

const ok = (data: unknown) => HttpResponse.json({ code: 200, message: 'Success', data })

const signal = (): AbortSignal => new AbortController().signal

/** The captured list row and messages (crypto-cognition-py, 2026-10-21), trimmed. */
const SESSION_ROW = {
  sessionId: 'session-74cb20858d01aeee',
  userId: 54,
  symbol: 'BTC-USDT',
  title: '请先查询项目内证据，概述 BTC-USDT 当前行情与预警',
  createdAt: '2026-10-21T03:48:39.412805Z',
  updatedAt: '2026-10-21T03:48:39.441794Z',
  messageCount: 2,
}

const MESSAGES = [
  {
    messageId: '068d76c7',
    sessionId: 'session-74cb20858d01aeee',
    role: 'user',
    content: '请先查询项目内证据',
    steps: [],
    viewSpec: null,
    grounded: null,
    evidenceCount: null,
    createdAt: '2026-10-21T03:48:39.448577Z',
  },
  {
    messageId: '256a99d6',
    sessionId: 'session-74cb20858d01aeee',
    role: 'assistant',
    content: 'LLM 推理当前降级',
    steps: [
      {
        stepIndex: 0,
        thought: null,
        actionName: 'query_kline',
        actionInput: { limit: 48, symbol: 'BTC-USDT' },
        observation: { count: 5 },
      },
    ],
    viewSpec: { type: 'KLINE_TREND', title: 'BTC-USDT · 1h', data: { klines: [], interval: '1h' } },
    grounded: true,
    evidenceCount: 8,
    isTemplateFallback: true,
    fallbackReason: 'tool_call_budget_exhausted',
    createdAt: '2026-10-21T03:48:50.000000Z',
  },
]

async function errorOf(promise: Promise<unknown>): Promise<unknown> {
  try {
    await promise
  } catch (error) {
    return error
  }
  throw new Error('expected a failure')
}

describe('the saved conversations', () => {
  it('reads the list, with no data as no conversations [C-C7-72→M59] [C-C7-41]', async () => {
    server.use(http.get('/api/cognition/chat/sessions', () => ok([SESSION_ROW, { sessionId: 'session-bare' }])))
    expect(await fetchSessions(clientOf(), signal())).toEqual([
      {
        sessionId: 'session-74cb20858d01aeee',
        title: '请先查询项目内证据，概述 BTC-USDT 当前行情与预警',
        symbol: 'BTC-USDT',
        messageCount: 2,
        updatedAt: Date.parse('2026-10-21T03:48:39.441794Z'),
      },
      { sessionId: 'session-bare', title: undefined, symbol: undefined, messageCount: undefined, updatedAt: undefined },
    ])

    server.use(http.get('/api/cognition/chat/sessions', () => ok(null)))
    expect(await fetchSessions(clientOf(), signal())).toEqual([])
  })

  it('says the cognition service is down when the envelope says 503, not that there is nothing', async () => {
    server.use(
      http.get('/api/cognition/chat/sessions', () =>
        HttpResponse.json({ code: 503, message: '认知服务暂不可用，请稍后重试', data: null }),
      ),
    )
    const error = await errorOf(fetchSessions(clientOf(), signal()))
    expect(error).toBeInstanceOf(ApiError)
    expect(error instanceof ApiError ? error.kind : undefined).toBe('server')
  })

  it('reads a conversation’s messages with their full steps and roles', async () => {
    let asked = ''
    server.use(
      http.get('/api/cognition/chat/sessions/:id/messages', ({ params }) => {
        asked = String(params['id'])
        return ok(MESSAGES)
      }),
    )
    const messages = await fetchSessionMessages(clientOf(), 'session-74cb20858d01aeee', signal())
    expect(asked).toBe('session-74cb20858d01aeee')
    expect(messages[0]).toEqual({
      role: 'user',
      messageId: '068d76c7',
      text: '请先查询项目内证据',
      at: Date.parse('2026-10-21T03:48:39.448577Z'),
    })
    expect(messages[1]).toMatchObject({
      role: 'agent',
      reply: {
        answer: 'LLM 推理当前降级',
        messageId: '256a99d6',
        grounded: true,
        evidenceCount: 8,
        templateFallback: true,
        steps: [{ action: 'query_kline', input: '{"limit":48,"symbol":"BTC-USDT"}', observation: '{"count":5}' }],
        view: { type: 'KLINE_TREND', title: 'BTC-USDT · 1h' },
      },
    })
  })

  it('refuses a malformed list or message list rather than guessing [C-C7-74]', async () => {
    server.use(http.get('/api/cognition/chat/sessions', () => ok([{ sessionId: 7 }])))
    expect((await errorOf(fetchSessions(clientOf(), signal()))) instanceof ApiError).toBe(true)
    server.use(http.get('/api/cognition/chat/sessions', () => ok({ sessions: [] })))
    expect((await errorOf(fetchSessions(clientOf(), signal()))) instanceof ApiError).toBe(true)
    server.use(http.get('/api/cognition/chat/sessions/:id/messages', () => ok({ messages: [] })))
    expect((await errorOf(fetchSessionMessages(clientOf(), 'session-x0000001', signal()))) instanceof ApiError).toBe(
      true,
    )
    server.use(http.get('/api/cognition/chat/sessions/:id/messages', () => ok([{ role: 'user' }])))
    expect((await errorOf(fetchSessionMessages(clientOf(), 'session-x0000001', signal()))) instanceof ApiError).toBe(
      true,
    )
  })

  it('deletes a conversation only when the server confirms that very one', async () => {
    server.use(
      http.delete('/api/cognition/chat/sessions/:id', ({ params }) => ok({ deleted: true, sessionId: params['id'] })),
    )
    expect(await deleteSession(clientOf(), 'session-a0000001')).toBe(true)
    server.use(http.delete('/api/cognition/chat/sessions/:id', () => ok({ deleted: true, sessionId: 'session-other' })))
    expect(await deleteSession(clientOf(), 'session-a0000001')).toBe(false)
    server.use(http.delete('/api/cognition/chat/sessions/:id', () => ok({ deleted: 'yes' })))
    expect((await errorOf(deleteSession(clientOf(), 'session-a0000001'))) instanceof ApiError).toBe(true)
  })
})

const TRIAL = {
  ruleName: 'rise',
  symbol: 'BTC-USDT',
  interval: '1m',
  totalTriggers: 2,
  triggerFrequencyPerDay: 2,
  matchedTimes: ['2026-10-21 03:00:00', '2026-10-21 05:30:00'],
  diagnostics: '样本充足',
  status: 'ADVISORY_PASS',
  engine: 'DETERMINISTIC_IR_V2_APPROXIMATION',
  sampleBars: 1440,
  unknownBars: 0,
  unknownReasons: {},
  observedDays: 1,
  limitations: ['近似评估，不等价于 Flink 生产执行'],
}

describe('the local commands’ requests', () => {
  it('compile and try a rule at their endpoints, passing the signal and reading UTC moments [C-C7-73]', async () => {
    const bodies: unknown[] = []
    server.use(
      http.post('/api/cognition/cep/compile', async ({ request }) => {
        bodies.push(await request.json())
        return ok(COMPILED_CEP_RULE)
      }),
      http.post('/api/cognition/cep/dryrun', async ({ request }) => {
        bodies.push(await request.json())
        return ok(TRIAL)
      }),
    )
    const client = clientOf()
    const compiled = await compileRule(client, 'BTC-USDT', ' 放量上涨 ', signal())
    const trial = await tryRule(client, compiled, signal())
    expect(bodies).toEqual([{ symbol: 'BTC-USDT', rule: '放量上涨' }, { compiledRuleJson: COMPILED_CEP_RULE }])
    expect(trial).toEqual({
      status: 'ADVISORY_PASS',
      engine: 'DETERMINISTIC_IR_V2_APPROXIMATION',
      sampleBars: 1440,
      unknownBars: 0,
      unknownReasons: [],
      observedDays: 1,
      totalTriggers: 2,
      perDay: 2,
      matchedAt: [Date.parse('2026-10-21T03:00:00Z'), Date.parse('2026-10-21T05:30:00Z')],
      diagnostics: '样本充足',
      limitations: ['近似评估，不等价于 Flink 生产执行'],
    })

    const stopped = new AbortController()
    stopped.abort()
    const aborted = await errorOf(compileRule(client, 'BTC-USDT', '放量', stopped.signal))
    expect(aborted instanceof ApiError ? aborted.kind : undefined).toBe('aborted')
  })

  it('refuses an input the backend would refuse, before sending it [C-C7-73]', async () => {
    const sent = vi.fn<() => void>()
    server.use(
      http.post('/api/cognition/cep/compile', () => {
        sent()
        return ok('{}')
      }),
    )
    const client = clientOf()
    await expect(compileRule(client, 'BTC-USDT', 'x'.repeat(4_001), signal())).rejects.toBeInstanceOf(RangeError)
    await expect(compileRule(client, 'B'.repeat(65), '放量', signal())).rejects.toBeInstanceOf(RangeError)
    await expect(compileRule(client, 'BTC-USDT', '   ', signal())).rejects.toBeInstanceOf(RangeError)
    await expect(tryRule(client, 'x'.repeat(64_001), signal())).rejects.toBeInstanceOf(RangeError)
    await expect(
      replayWithout(
        client,
        { symbol: 'BTC-USDT', targetTime: '2026-10-21 03:00:00', txHash: 'x'.repeat(257) },
        signal(),
      ),
    ).rejects.toBeInstanceOf(RangeError)
    expect(sent).not.toHaveBeenCalled()
  })

  it('refuses a refusal, an empty rule, moments that are not text and a trial without its fields [C-C7-74]', async () => {
    const client = clientOf()
    server.use(http.post('/api/cognition/cep/compile', () => new HttpResponse(null, { status: 403 })))
    const forbidden = await errorOf(compileRule(client, 'BTC-USDT', '放量', signal()))
    expect(forbidden instanceof ApiError ? forbidden.kind : undefined).toBe('forbidden')
    server.use(http.post('/api/cognition/cep/compile', () => ok('')))
    expect((await errorOf(compileRule(client, 'BTC-USDT', '放量', signal()))) instanceof ApiError).toBe(true)
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, matchedTimes: [1, 2] })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, status: undefined })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, matchedTimes: ['not-a-time'] })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, unknownReasons: { GAP: -1 } })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, unknownReasons: [] })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, limitations: ['valid', 1] })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
  })

  it.each([{}, { unknownReasons: null, limitations: null }])(
    'keeps absent replay metadata unknown: %j',
    async (metadata) => {
      const client = clientOf()
      server.use(
        http.post('/api/cognition/cep/dryrun', () =>
          ok({ status: 'INSUFFICIENT_DATA', matchedTimes: [], ...metadata }),
        ),
      )
      expect(await tryRule(client, '{}', signal())).toMatchObject({
        sampleBars: undefined,
        unknownBars: undefined,
        totalTriggers: undefined,
        perDay: undefined,
        unknownReasons: [],
        matchedAt: [],
        limitations: [],
      })
    },
  )

  it('refuses a non-array limitation rather than inventing an empty list', async () => {
    const client = clientOf()
    server.use(http.post('/api/cognition/cep/dryrun', () => ok({ ...TRIAL, limitations: 1 })))
    expect((await errorOf(tryRule(client, '{}', signal()))) instanceof ApiError).toBe(true)
  })

  it('replays with the moment as UTC text, and refuses a replay with a gap in a track [C-C7-73] [C-C7-74]', async () => {
    const replay = {
      symbol: 'BTC-USDT',
      targetTime: '2026-10-21T03:35:00Z',
      excludedTxHash: '0xabc',
      excludedVolumeUsd: 1_200_000,
      timestamps: ['2026-10-21 03:34:00', '2026-10-21 03:35:00'],
      realPrices: [82_000, 82_100],
      counterfactualPrices: [82_000, 82_040],
      realRsi: [51, 55],
      counterfactualRsi: [51, 53],
      narrative: '### 反事实敏感性分析（非因果估计）',
      provenance: 'DERIVED',
      causalClaim: false,
      modelAssumptions: [],
    }
    let body: unknown
    server.use(
      http.post('/api/cognition/sandbox/replay', async ({ request }) => {
        body = await request.json()
        return ok(replay)
      }),
    )
    const client = clientOf()
    const result = await replayWithout(
      client,
      { symbol: 'BTC-USDT', targetTime: '2026-10-21 03:35:00', txHash: '0xabc' },
      signal(),
    )
    expect(body).toEqual({ symbol: 'BTC-USDT', targetTime: '2026-10-21 03:35:00', excludeWhaleTxHash: '0xabc' })
    expect(result).toMatchObject({
      targetAt: Date.parse('2026-10-21T03:35:00Z'),
      times: [Date.parse('2026-10-21T03:34:00Z'), Date.parse('2026-10-21T03:35:00Z')],
      causalClaim: false,
    })

    server.use(http.post('/api/cognition/sandbox/replay', () => ok({ ...replay, realRsi: [51, null] })))
    expect(
      (await errorOf(
        replayWithout(client, { symbol: 'BTC-USDT', targetTime: '2026-10-21 03:35:00', txHash: '0xabc' }, signal()),
      )) instanceof ApiError,
    ).toBe(true)
  })
})

describe('the usage events', () => {
  it('sends the extra as JSON text, keeps a zero latency, and falls back to {} when too long [C-C7-75→M59] [C-C7-76→M59]', async () => {
    const bodies: unknown[] = []
    server.use(
      http.post('/api/cognition/kpi/event', async ({ request }) => {
        bodies.push(await request.json())
        return ok(null)
      }),
    )
    const client = clientOf()
    await recordKpiEvent(client, {
      eventType: 'agent_chat_response',
      alertId: undefined,
      symbol: 'BTC-USDT',
      latencyMs: 0,
      clientTs: 5,
      extra: { source: 'agent-chat' },
    })
    await recordKpiEvent(client, {
      eventType: 'agent_chat_feedback',
      alertId: 'alert-1',
      symbol: 'BTC-USDT',
      latencyMs: undefined,
      clientTs: 6,
      extra: { long: 'x'.repeat(16_384) },
    })
    expect(bodies).toEqual([
      {
        eventType: 'agent_chat_response',
        symbol: 'BTC-USDT',
        latencyMs: 0,
        clientTs: 5,
        extra: '{"source":"agent-chat"}',
      },
      { eventType: 'agent_chat_feedback', alertId: 'alert-1', symbol: 'BTC-USDT', clientTs: 6, extra: '{}' },
    ])
  })

  it('never fails the reader when the event cannot be recorded [C-C7-76→M59]', async () => {
    server.use(http.post('/api/cognition/kpi/event', () => new HttpResponse(null, { status: 500 })))
    await expect(
      recordKpiEvent(clientOf(), {
        eventType: 'agent_chat_response',
        alertId: undefined,
        symbol: undefined,
        latencyMs: 1,
        clientTs: 1,
        extra: {},
      }),
    ).resolves.toBeUndefined()
  })
})
