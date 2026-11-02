import { describe, expect, it } from 'vitest'

import { agentReplyOf } from '@/domains/cognition/api/dto'
import { copilotLaunchOf } from '@/domains/cognition/model/launch'
import { toolText } from '@/domains/cognition/model/reply'
import { refusalText, TurnFailure } from '@/domains/cognition/model/turn'
import { progressAfter, progressStart, type TurnProgress } from '@/domains/cognition/model/progress'
import { eventOf, type StreamEvent } from '@/domains/cognition/model/stream-protocol'
import { CAPTURED_TURN, frameOf } from '@test/fixtures/chat-stream'

describe('the answer', () => {
  it.each([
    ['answer', { answer: 1 }],
    ['sessionId', { sessionId: 3 }],
    ['mode', { mode: true }],
    ['grounded', { grounded: 'yes' }],
    ['isTemplateFallback', { isTemplateFallback: 1 }],
    ['truncated', { truncated: 'no' }],
    ['evidenceCount', { evidenceCount: -1 }],
    ['evidenceCount', { evidenceCount: 1.5 }],
    ['tokensIn', { tokensIn: 'many' }],
    ['totalLatencyMs', { totalLatencyMs: Number.POSITIVE_INFINITY }],
    ['viewSpec', { viewSpec: 5 }],
    ['steps', { steps: 'none' }],
    ['steps', { steps: [{ stepIndex: 'first' }] }],
  ])('refuses an answer whose %s has the wrong type [C-C7-69]', (_, fields) => {
    expect(() => agentReplyOf({ answer: '结论', ...fields })).toThrow(TypeError)
  })

  it('takes null as absent, leaves the input untouched, and keeps an unknown fallback flag unknown [C-C7-70]', () => {
    const input = Object.freeze({
      answer: '结论',
      grounded: null,
      evidenceCount: null,
      isTemplateFallback: null,
      viewSpec: null,
      steps: null,
      unknownField: 'kept out',
    })

    const reply = agentReplyOf(input)

    expect(reply).toMatchObject({
      grounded: undefined,
      evidenceCount: undefined,
      templateFallback: undefined,
      view: undefined,
    })
    expect(reply.steps).toEqual([])
    expect(agentReplyOf({ answer: 'a', isTemplateFallback: false }).templateFallback).toBe(false)
    expect(agentReplyOf({ answer: 'a', isTemplateFallback: true }).templateFallback).toBe(true)
  })

  it('takes the streamed answer when the final event leaves it out, and reads steps and views', () => {
    const reply = agentReplyOf(
      {
        steps: [
          { stepIndex: 0, actionName: 'query_kline', latencyMs: 12, actionInput: { limit: 48 }, observation: 'ok' },
          { actionName: 'final_answer' },
        ],
        viewSpec: '{"type":"KLINE_TREND","title":" K 线 ","data":{"klines":[]}}',
        createdAt: '2026-10-21T03:48:39Z',
      },
      '流式答案',
    )
    expect(reply.answer).toBe('流式答案')
    expect(reply.createdAt).toBe(Date.parse('2026-10-21T03:48:39Z'))
    expect(reply.steps).toEqual([
      {
        position: 0,
        number: 1,
        action: 'query_kline',
        thought: undefined,
        durationMs: 12,
        input: '{"limit":48}',
        observation: 'ok',
      },
      {
        position: 1,
        number: 2,
        action: 'final_answer',
        thought: undefined,
        durationMs: undefined,
        input: undefined,
        observation: undefined,
      },
    ])
    expect(reply.view).toEqual({ type: 'KLINE_TREND', title: 'K 线', data: { klines: [] } })
    expect(agentReplyOf({ answer: 'a', viewSpec: '{}' }).view).toBeUndefined()
    expect(() => agentReplyOf({ steps: [] })).toThrow(TypeError)
  })
})

describe('a launch', () => {
  it('knows a closed set of kinds, whatever their case [C-C7-01]', () => {
    expect(copilotLaunchOf({ kind: 'alert' }).kind).toBe('ALERT')
    expect(copilotLaunchOf({ kind: ' market ' }).kind).toBe('MARKET')
    expect(copilotLaunchOf({ kind: 'SOMETHING' }).kind).toBe('GENERAL')
    expect(copilotLaunchOf({}).label).toBe('全局智能研判')
    expect(copilotLaunchOf({ kind: 'OPERATIONS' }).label).toBe('来自运行总览')
  })

  it('normalizes the pair, the alert id, the moment and the evidence nodes, and freezes the result [C-C7-02]', () => {
    const launch = copilotLaunchOf({
      kind: 'ALERT',
      symbol: 'ethusdt',
      alertId: 42,
      alertRecordId: 7,
      at: '2026-10-21T03:35:26Z',
      evidenceNodeIds: ' a , b,a,, c ',
      label: '  来自预警  ',
      initialMessage: '  请诊断  ',
    })
    expect(launch).toEqual({
      kind: 'ALERT',
      symbol: 'ETH-USDT',
      alertId: '42',
      alertRecordId: 7,
      at: Date.parse('2026-10-21T03:35:26Z'),
      evidenceNodeIds: ['a', 'b', 'c'],
      sourceRoute: '',
      label: '来自预警',
      initialMessage: '请诊断',
    })
    expect(Object.isFrozen(launch)).toBe(true)
    expect(Object.isFrozen(launch.evidenceNodeIds)).toBe(true)
    expect(copilotLaunchOf({ symbol: '??', at: -5, alertRecordId: 1.5 })).toMatchObject({
      symbol: 'BTC-USDT',
      at: undefined,
      alertRecordId: undefined,
    })
    expect(
      copilotLaunchOf({ evidenceNodeIds: Array.from({ length: 30 }, (_, index) => `n${String(index)}`) })
        .evidenceNodeIds,
    ).toHaveLength(20)
  })
})

/** The captured turn's events, read as the stream reader reads them. */
const CAPTURED_EVENTS: StreamEvent[] = CAPTURED_TURN.flatMap((each, index) => {
  const event = eventOf(frameOf(each.event, index + 1, each.payload))
  return event === undefined ? [] : [event]
})

const replay = (): TurnProgress => CAPTURED_EVENTS.reduce(progressAfter, progressStart)

describe('the progress of a turn', () => {
  it('follows the captured turn: rounds, each tool and whether it became evidence', () => {
    const progress = replay()

    expect(progress.accepted).toBe(true)
    expect(progress.round).toBe(2)
    expect(progress.concluding).toBe(true)
    expect(progress.tools).toHaveLength(12)
    const firstRound = progress.tools.filter((run) => run.round === 0)
    expect(firstRound.map((run) => [run.tool, run.status, run.evidence?.source])).toEqual([
      ['query_kline', 'returned', 'canonical-kline'],
      ['query_alerts', 'returned', 'mysql/alert_record'],
      ['query_funding_rate', 'returned', undefined],
      ['query_orderbook_snapshot', 'failed', undefined],
      ['query_arbitrage_events', 'returned', undefined],
    ])
    expect(progress.tools.map((run) => run.id)).toEqual(Array.from({ length: 12 }, (_, index) => index))
    expect(progress.answer).toMatch(/^LLM 推理当前降级/)
  })

  it('pairs a repeated tool of the same round with its own start', () => {
    const lastRound = replay().tools.filter((run) => run.round === 2)
    expect(lastRound.map((run) => [run.tool, run.status, run.evidence?.provenance])).toEqual([
      ['query_alerts', 'returned', 'DERIVED'],
      ['query_alerts', 'returned', 'DERIVED'],
    ])
  })

  it('reads an unknown provenance as UNKNOWN and ignores events without a tool [A-W7-43→M69]', () => {
    const started = progressAfter(progressStart, {
      type: 'tool_status',
      sequence: 1,
      payload: { stepIndex: 0, tool: 'query_kline', status: 'started' },
    })
    const noted = progressAfter(started, {
      type: 'evidence',
      sequence: 2,
      payload: { stepIndex: 0, tool: 'query_kline', provenance: 'made-up' },
    })
    expect(noted.tools[0]?.evidence).toEqual({ provenance: 'UNKNOWN', source: undefined, retrievedAt: undefined })
    expect(progressAfter(noted, { type: 'tool_status', sequence: 3, payload: { status: 'started' } })).toBe(noted)
  })
})

/** An event of `type`, for the progress rules. */
const at = (type: StreamEvent['type'], payload: Record<string, unknown>, sequence = 1): StreamEvent => ({
  type,
  sequence,
  payload,
})

describe('the progress of a turn · uncommon events', () => {
  it('records a tool that ended without a start, and evidence for a tool not seen yet [A-W7-43→M69]', () => {
    const ended = progressAfter(
      progressStart,
      at('tool_status', { stepIndex: 1, tool: 'query_alerts', status: 'failed' }),
    )
    expect(ended.tools).toEqual([{ id: 0, round: 1, tool: 'query_alerts', status: 'failed', evidence: undefined }])

    const noted = progressAfter(
      ended,
      at('evidence', {
        stepIndex: 1,
        tool: 'get_model_prediction',
        provenance: 'observed',
        retrievedAt: '2026-10-21T03:48:46Z',
      }),
    )
    expect(noted.tools[1]).toEqual({
      id: 1,
      round: 1,
      tool: 'get_model_prediction',
      status: 'returned',
      evidence: { provenance: 'OBSERVED', source: undefined, retrievedAt: Date.parse('2026-10-21T03:48:46Z') },
    })
    expect(progressAfter(noted, at('evidence', { provenance: 'DERIVED' }))).toBe(noted)
  })

  it('ignores an unknown tool status, a delta without text and a step without a round', () => {
    const started = progressAfter(progressStart, at('tool_status', { tool: 'query_kline', status: 'started' }))
    expect(started.tools[0]?.round).toBe(0)
    expect(progressAfter(started, at('tool_status', { tool: 'query_kline', status: 'paused' }))).toBe(started)
    expect(progressAfter(started, at('delta', { text: 3 }))).toBe(started)
    expect(progressAfter(started, at('step', { stepIndex: -1 })).round).toBeUndefined()
    expect(
      progressAfter(started, at('evidence', { tool: 'query_kline', retrievedAt: 'later' })).tools[0]?.evidence,
    ).toEqual({
      provenance: 'UNKNOWN',
      source: undefined,
      retrievedAt: undefined,
    })
    for (const type of ['stage', 'failed', 'cancelled', 'error', 'done'] as const) {
      expect(progressAfter(started, at(type, {}))).toBe(started)
    }
  })
})

/** How a refusal with these details is named. */
const refused = (details: Partial<ConstructorParameters<typeof TurnFailure>[0]>): string =>
  refusalText(new TurnFailure({ kind: 'refused', reason: 'http_400', ...details }))

describe('turn failures', () => {
  it('names a refusal by the server’s reason, then by status, then by its message', () => {
    expect(refused({ reason: 'chat_turn_in_progress' })).toBe('你已有一轮研判在进行')
    expect(refused({ reason: 'chat_request_id_conflict' })).toBe('这一轮研判的编号与已提交的冲突')
    expect(refused({ reason: 'chat_session_invalidated' })).toBe('该会话已失效')
    expect(refused({ status: 429 })).toBe('同时进行的研判已满')
    expect(refused({ status: 409 })).toBe('该会话已有研判在进行')
    expect(refused({ status: 422, serverMessage: 'requestId: size must be between 8 and 64' })).toBe(
      'requestId: size must be between 8 and 64',
    )
    expect(refused({ status: 400 })).toBe('研判请求被拒绝')
  })

  it('carries what the conversation needs to say', () => {
    const failure = new TurnFailure(
      { kind: 'refused', reason: 'chat_session_turn_in_progress', status: 409, retryAfterSeconds: 3 },
      { cause: new Error('busy') },
    )
    expect(failure).toMatchObject({ name: 'TurnFailure', kind: 'refused', status: 409, retryAfterSeconds: 3 })
    expect(failure.message).toContain('refused (chat_session_turn_in_progress)')
    expect(failure.cause).toBeInstanceOf(Error)
  })
})

describe('tool names', () => {
  it('names the tools the investigation calls and shows an unknown one as it is', () => {
    expect(toolText('query_orderbook_snapshot')).toBe('盘口快照')
    expect(toolText('final_answer')).toBe('给出结论')
    expect(toolText('new_tool')).toBe('new_tool')
  })
})
