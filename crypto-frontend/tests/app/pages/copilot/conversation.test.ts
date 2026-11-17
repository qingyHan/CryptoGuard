import { describe, expect, it } from 'vitest'

import { copilotLaunchOf } from '@/domains/cognition/model/launch'
import {
  TurnFailure,
  type AgentReply,
  type ChatTurn,
  type KpiEvent,
  type Replay,
  type RuleTrial,
  type StoredMessage,
} from '@/domains/cognition'
import { createConversation, sendBlocker } from '@/pages/copilot/conversation'
import { ApiError } from '@/shared/lib/errors'

const reply = (answer: string): AgentReply => ({
  answer,
  sessionId: undefined,
  correlationId: undefined,
  messageId: undefined,
  createdAt: undefined,
  grounded: undefined,
  evidenceCount: undefined,
  templateFallback: undefined,
  fallbackReason: undefined,
  dataMissingReason: undefined,
  truncated: false,
  steps: [],
  view: undefined,
})

/** A promise the test settles. */
function deferred<T>() {
  const settle: { resolve?: (value: T) => void; reject?: (error: unknown) => void } = {}
  const promise = new Promise<T>((resolve, reject) => {
    settle.resolve = resolve
    settle.reject = reject
  })
  return {
    promise,
    resolve: (value: T) => settle.resolve?.(value),
    reject: (error: unknown) => settle.reject?.(error),
  }
}

/** A server whose turns, reads and commands the test settles one by one. */
function fakeServer(options: { draft?: string } = {}) {
  const turns: { turn: ChatTurn; resolve: (reply: AgentReply) => void; reject: (error: unknown) => void }[] = []
  const ask = (turn: ChatTurn): Promise<AgentReply> =>
    new Promise((resolve, reject) => {
      turns.push({ turn, resolve, reject })
      turn.signal.addEventListener('abort', () => {
        reject(new TurnFailure({ kind: 'stopped', reason: 'chat_stream_aborted' }))
      })
    })
  const histories: { sessionId: string; answer: ReturnType<typeof deferred<StoredMessage[]>> }[] = []
  const deletions: { sessionId: string; answer: ReturnType<typeof deferred<boolean>> }[] = []
  const compiles: { request: { symbol: string; rule: string }; answer: ReturnType<typeof deferred<string>> }[] = []
  const trials: { compiled: string; answer: ReturnType<typeof deferred<RuleTrial>> }[] = []
  const replays: {
    request: { symbol: string; targetTime: string; txHash: string }
    answer: ReturnType<typeof deferred<Replay>>
  }[] = []
  const events: KpiEvent[] = []
  const stored = { draft: options.draft ?? '' }
  let sessionsChanged = 0
  let id = 0
  const conversation = createConversation({
    ask,
    history: (sessionId) => {
      const answer = deferred<StoredMessage[]>()
      histories.push({ sessionId, answer })
      return answer.promise
    },
    compileRule: ({ symbol, rule }) => {
      const answer = deferred<string>()
      compiles.push({ request: { symbol, rule }, answer })
      return answer.promise
    },
    tryRule: ({ compiled }) => {
      const answer = deferred<RuleTrial>()
      trials.push({ compiled, answer })
      return answer.promise
    },
    replay: ({ request }) => {
      const answer = deferred<Replay>()
      replays.push({ request, answer })
      return answer.promise
    },
    deleteSession: (sessionId) => {
      const answer = deferred<boolean>()
      deletions.push({ sessionId, answer })
      return answer.promise
    },
    record: (event) => {
      events.push(event)
    },
    sessionsChanged: () => {
      sessionsChanged += 1
    },
    drafts: {
      read: () => stored.draft,
      write: (text) => {
        stored.draft = text
      },
    },
    now: () => 1_000,
    newId: () => `id-${String((id += 1))}`,
  })
  return {
    conversation,
    turns,
    histories,
    deletions,
    compiles,
    trials,
    replays,
    events,
    stored,
    sessionsChanged: () => sessionsChanged,
  }
}

const settle = (): Promise<void> => new Promise((resolve) => setTimeout(resolve, 0))

const ALERT = copilotLaunchOf({
  kind: 'ALERT',
  symbol: 'SOL-USDT',
  alertId: 'alert-1',
  label: '来自预警列表 · SOL-USDT',
  initialMessage: '请诊断这条预警',
})
const MARKET = copilotLaunchOf({ kind: 'MARKET', symbol: 'ETH-USDT', initialMessage: '请研判 ETH' })

describe('the workspace conversation', () => {
  it('puts a handed-over question in the composer without sending anything [C-C7-15]', () => {
    const { conversation, turns } = fakeServer()

    conversation.offer(ALERT)

    expect(conversation.snapshot()).toMatchObject({
      context: ALERT,
      draft: '请诊断这条预警',
      messages: [],
      running: undefined,
    })
    expect(turns).toHaveLength(0)
  })

  it('keeps what the reader typed when the subject carries no question', () => {
    const { conversation } = fakeServer()
    conversation.setDraft('我自己的问题')
    conversation.offer(copilotLaunchOf({ kind: 'GENERAL' }))
    expect(conversation.snapshot().draft).toBe('我自己的问题')
  })

  it('sends the draft as one turn in a client-made session, for the subject’s pair [C-C7-27]', async () => {
    const { conversation, turns } = fakeServer()
    conversation.offer(ALERT)

    conversation.send()

    expect(turns).toHaveLength(1)
    const sent = turns[0]?.turn
    expect(sent?.sessionId).toMatch(/^session-/)
    expect(sent).toMatchObject({ symbol: 'SOL-USDT', message: '请诊断这条预警' })
    // The subject travels with the turn.
    expect(sent?.context).toEqual({ kind: 'ALERT', alertId: 'alert-1', evidenceNodeIds: [] })
    expect(sent?.requestId).not.toBe('')
    expect(conversation.snapshot().draft).toBe('')
    expect(conversation.snapshot().messages).toMatchObject([{ role: 'user', text: '请诊断这条预警' }])
    expect(conversation.snapshot().running?.progress.accepted).toBe(false)

    turns[0]?.resolve(reply('结论'))
    await settle()
    expect(conversation.snapshot().running).toBeUndefined()
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({ role: 'agent', reply: { answer: '结论' } })

    conversation.setDraft('继续')
    conversation.send()
    expect(turns[1]?.turn.sessionId).toBe(sent?.sessionId)
    expect(turns[1]?.turn.requestId).not.toBe(sent?.requestId)
  })

  it('sends nothing for a blank draft or while a turn runs', () => {
    const { conversation, turns } = fakeServer()
    conversation.setDraft('   ')
    conversation.send()
    conversation.setDraft('一')
    conversation.send()
    conversation.setDraft('二')
    conversation.send()
    expect(turns).toHaveLength(1)
  })

  it('makes a new subject wait while a turn runs, and lets it replace the conversation only once idle [C-C7-10]', async () => {
    const { conversation, turns } = fakeServer()
    conversation.offer(ALERT)
    conversation.send()
    const firstSession = conversation.snapshot().sessionId

    conversation.offer(MARKET)
    expect(conversation.snapshot()).toMatchObject({ context: ALERT, pending: MARKET })
    conversation.acceptPending()
    expect(conversation.snapshot().context).toBe(ALERT)

    turns[0]?.resolve(reply('结论'))
    await settle()
    conversation.acceptPending()
    expect(conversation.snapshot()).toMatchObject({
      context: MARKET,
      pending: undefined,
      messages: [],
      draft: '请研判 ETH',
    })
    expect(conversation.snapshot().sessionId).not.toBe(firstSession)
  })

  it('asks before replacing a conversation that already has messages, and can ignore the new subject', async () => {
    const { conversation, turns } = fakeServer()
    conversation.offer(ALERT)
    conversation.send()
    turns[0]?.resolve(reply('结论'))
    await settle()

    conversation.offer(MARKET)
    expect(conversation.snapshot().pending).toBe(MARKET)
    conversation.dismissPending()
    expect(conversation.snapshot()).toMatchObject({ context: ALERT, pending: undefined })
    expect(conversation.snapshot().messages).toHaveLength(2)
  })

  it('stopping keeps the confirmed session, says the outcome is unconfirmed and sends nothing again [C-C7-38]', async () => {
    const { conversation, turns } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.turn.onEvent({ type: 'session', sequence: 1, payload: { sessionId: turns[0].turn.sessionId } })
    expect(conversation.snapshot().sessionConfirmed).toBe(true)
    const session = conversation.snapshot().sessionId

    conversation.stop()
    await settle()

    expect(conversation.snapshot()).toMatchObject({ running: undefined, sessionId: session, sessionConfirmed: true })
    const notice = conversation.snapshot().messages.at(-1)
    expect(notice?.role).toBe('notice')
    expect(notice?.role === 'notice' ? notice.text : '').toContain('已停止接收')
    expect(turns).toHaveLength(1)
  })

  it('a refused turn says why and how long to wait, and puts the question back [C-C7-65]', async () => {
    const { conversation, turns } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.reject(
      new TurnFailure({ kind: 'refused', reason: 'chat_session_turn_in_progress', status: 409, retryAfterSeconds: 5 }),
    )
    await settle()

    expect(conversation.snapshot().messages.at(-1)).toMatchObject({
      role: 'notice',
      tone: 'warning',
      text: '该会话已有研判在进行，约 5 秒后可重试。这次提问没有执行，问题已放回输入框。',
    })
    expect(conversation.snapshot().draft).toBe('问')
  })

  it('a broken stream keeps the session and says the server may still save the answer [C-C7-37]', async () => {
    const { conversation, turns } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    const session = conversation.snapshot().sessionId
    turns[0]?.reject(new TurnFailure({ kind: 'interrupted', reason: 'sequence_gap' }))
    await settle()

    expect(conversation.snapshot().sessionId).toBe(session)
    const notice = conversation.snapshot().messages.at(-1)
    expect(notice?.role === 'notice' ? notice.text : '').toContain('推理流已中断（sequence_gap）')
    expect(conversation.snapshot().draft).toBe('')
  })

  it('follows the turn’s events into its progress', () => {
    const { conversation, turns } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    const turn = turns[0]?.turn
    turn?.onEvent({ type: 'step', sequence: 1, payload: { stepIndex: 0, status: 'reasoning' } })
    turn?.onEvent({
      type: 'tool_status',
      sequence: 2,
      payload: { stepIndex: 0, tool: 'query_kline', status: 'started' },
    })
    expect(conversation.snapshot().running?.progress).toMatchObject({
      round: 0,
      tools: [{ tool: 'query_kline', status: 'running' }],
    })
  })

  it('a new conversation is refused while a turn runs, and the late end of a stopped turn does not reach the next one', async () => {
    const { conversation, turns } = fakeServer()
    conversation.offer(ALERT)
    conversation.send()
    conversation.restart()
    expect(conversation.snapshot().messages).toHaveLength(1)

    conversation.stop()
    await settle()
    conversation.restart()
    expect(conversation.snapshot()).toMatchObject({ context: ALERT, messages: [], draft: '' })
    turns[0]?.resolve(reply('迟到的结论'))
    await settle()
    expect(conversation.snapshot().messages).toEqual([])
  })

  it('tells its listeners of every change and forgets them when disposed', () => {
    const { conversation, turns } = fakeServer()
    let changes = 0
    conversation.subscribe(() => {
      changes += 1
    })
    conversation.setDraft('问')
    conversation.send()
    expect(changes).toBe(2)

    conversation.dispose()
    expect(turns[0]?.turn.signal.aborted).toBe(true)
    conversation.setDraft('又')
    expect(changes).toBe(2)
  })
})

const answered = (overrides: Partial<AgentReply> = {}): AgentReply => ({
  ...reply('结论'),
  sessionId: 'session-saved',
  messageId: 'message-1',
  correlationId: 'agent-session-saved-1',
  createdAt: 900,
  ...overrides,
})

const STORED: StoredMessage[] = [
  { role: 'user', messageId: 'u-1', text: '旧问题', at: 500 },
  { role: 'agent', reply: answered({ answer: '旧结论' }) },
  { role: 'system', messageId: 's-1', text: '系统说明', at: 600 },
]

const SAVED = { sessionId: 'session-saved', symbol: 'ETH-USDT' }

describe('the conversation’s saved sessions', () => {
  it('restores the account’s draft without running anything, and keeps every edit [C-C7-16]', () => {
    const { conversation, turns, histories, stored } = fakeServer({ draft: '没写完的问题' })
    expect(conversation.snapshot().draft).toBe('没写完的问题')
    expect(turns).toHaveLength(0)
    expect(histories).toHaveLength(0)

    conversation.setDraft('改过的问题')
    expect(stored.draft).toBe('改过的问题')
    conversation.send()
    expect(stored.draft).toBe('')
  })

  it('opens a saved session for its pair and shows its messages once read [C-C7-26→M59]', async () => {
    const { conversation, histories } = fakeServer()
    conversation.open(SAVED)
    expect(conversation.snapshot()).toMatchObject({
      sessionId: 'session-saved',
      sessionConfirmed: true,
      symbol: 'ETH-USDT',
      history: 'loading',
      messages: [],
    })
    expect(histories.map((read) => read.sessionId)).toEqual(['session-saved'])

    histories[0]?.answer.resolve(STORED)
    await settle()
    expect(conversation.snapshot().history).toBe('idle')
    expect(conversation.snapshot().messages).toMatchObject([
      { role: 'user', text: '旧问题' },
      { role: 'agent', id: 'message-1', live: false, reply: { answer: '旧结论' } },
      { role: 'notice', tone: 'info', text: '系统说明', review: false },
    ])
  })

  it('drops the answer to an older read, which neither fills nor unlocks the newer one [C-C7-18]', async () => {
    const { conversation, histories } = fakeServer()
    conversation.open(SAVED)
    conversation.open({ sessionId: 'session-other', symbol: undefined })

    histories[0]?.answer.resolve(STORED)
    await settle()
    expect(conversation.snapshot()).toMatchObject({ sessionId: 'session-other', history: 'loading', messages: [] })

    histories[1]?.answer.reject(new Error('read failed'))
    histories[0]?.answer.reject(new Error('late'))
    await settle()
    expect(conversation.snapshot().history).toBe('failed')
  })

  it('a new conversation is not filled by the late history of the previous one [C-C7-19]', async () => {
    const { conversation, histories } = fakeServer()
    conversation.open(SAVED)
    conversation.restart()
    histories[0]?.answer.resolve(STORED)
    await settle()
    expect(conversation.snapshot()).toMatchObject({ history: 'idle', messages: [], sessionConfirmed: false })
    expect(conversation.snapshot().sessionId).not.toBe('session-saved')
  })

  it('a failed read is not an empty session: sending stays blocked, the draft stays, a new read restores it [C-C7-24]', async () => {
    const { conversation, histories, turns } = fakeServer()
    conversation.open(SAVED)
    histories[0]?.answer.reject(new Error('down'))
    await settle()
    expect(conversation.snapshot().history).toBe('failed')
    expect(sendBlocker(conversation.snapshot())).toBe('历史消息未读取成功，请重新读取或开始新对话')

    conversation.setDraft('继续问')
    conversation.send()
    expect(turns).toHaveLength(0)
    expect(conversation.snapshot().draft).toBe('继续问')

    conversation.review()
    histories[1]?.answer.resolve(STORED)
    await settle()
    expect(conversation.snapshot().history).toBe('idle')
    conversation.send()
    expect(turns[0]?.turn).toMatchObject({ sessionId: 'session-saved', symbol: 'ETH-USDT', message: '继续问' })
  })

  it('while a turn runs, opening, starting and deleting sessions are refused (their controls are disabled)', async () => {
    const { conversation, turns, histories, deletions } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    const session = conversation.snapshot().sessionId

    conversation.open(SAVED)
    conversation.restart()
    await conversation.remove('session-saved')
    expect(conversation.snapshot().sessionId).toBe(session)
    expect(histories).toHaveLength(0)
    expect(deletions).toHaveLength(0)
    expect(conversation.snapshot().sessionNotice).toEqual({ tone: 'warning', text: '研判进行中，会话没有删除。' })

    conversation.stop()
    await settle()
    conversation.open(SAVED)
    expect(histories).toHaveLength(1)
    expect(turns).toHaveLength(1)
  })

  it('checks again when the deletion is confirmed: a turn started meanwhile keeps the session [C-C7-21]', async () => {
    const { conversation, deletions } = fakeServer()
    // The reader confirmed deleting, but a turn started before the confirmation came back.
    conversation.setDraft('问')
    conversation.send()
    await conversation.remove('session-saved')
    expect(deletions).toHaveLength(0)
  })

  it('a session being deleted cannot be sent to, and the draft waits [C-C7-22]', async () => {
    const { conversation, deletions, histories, turns } = fakeServer()
    conversation.open(SAVED)
    histories[0]?.answer.resolve(STORED)
    await settle()
    const removal = conversation.remove('session-saved')
    expect(conversation.snapshot().deleting).toEqual(['session-saved'])

    conversation.setDraft('还要问')
    conversation.send()
    expect(turns).toHaveLength(0)
    expect(sendBlocker(conversation.snapshot())).toBe('当前会话正在删除')
    expect(conversation.snapshot().draft).toBe('还要问')

    deletions[0]?.answer.resolve(true)
    await removal
    expect(conversation.snapshot()).toMatchObject({ deleting: [], messages: [], draft: '还要问' })
    expect(conversation.snapshot().sessionId).not.toBe('session-saved')
    expect(conversation.snapshot().sessionNotice).toEqual({ tone: 'positive', text: '会话已删除。' })
  })

  it('an unconfirmed or failed deletion keeps the session open and usable [C-C7-23]', async () => {
    const { conversation, deletions, histories, turns, sessionsChanged } = fakeServer()
    conversation.open(SAVED)
    histories[0]?.answer.resolve(STORED)
    await settle()

    const unconfirmed = conversation.remove('session-saved')
    deletions[0]?.answer.resolve(false)
    await unconfirmed
    expect(conversation.snapshot()).toMatchObject({ sessionId: 'session-saved', deleting: [] })
    expect(conversation.snapshot().sessionNotice?.text).toBe('服务端未确认删除，会话内容已保留，请核对历史列表。')

    const busy = conversation.remove('session-saved')
    deletions[1]?.answer.reject(new ApiError({ kind: 'business', endpoint: 'DELETE /x', status: 409, message: 'busy' }))
    await busy
    expect(conversation.snapshot().sessionNotice?.text).toBe('该会话有研判在进行，没有删除。')
    expect(conversation.snapshot().messages).toHaveLength(3)
    expect(sessionsChanged()).toBe(2)

    conversation.setDraft('继续')
    conversation.send()
    expect(turns[0]?.turn.sessionId).toBe('session-saved')
  })

  it('after an answer, reads the list again and records the answer with its exact fields [C-C7-28]', async () => {
    const { conversation, turns, events, sessionsChanged } = fakeServer()
    conversation.offer(ALERT)
    conversation.send()
    turns[0]?.resolve(answered({ grounded: true, evidenceCount: 3, templateFallback: false }))
    await settle()

    expect(sessionsChanged()).toBe(1)
    expect(events).toEqual([
      {
        eventType: 'agent_chat_response',
        alertId: 'alert-1',
        symbol: 'SOL-USDT',
        latencyMs: 0,
        clientTs: 1_000,
        extra: {
          source: 'agent-chat',
          sessionId: 'session-saved',
          messageId: 'message-1',
          correlationId: 'agent-session-saved-1',
          grounded: true,
          evidenceCount: 3,
          dataMissingReason: null,
          isTemplateFallback: false,
          fallbackReason: null,
          stepCount: 0,
          decisionTraceId: 'agent:session-saved:message-1',
          decisionTriggerTimestamp: 900,
        },
      },
    ])
  })

  it('a verdict reuses the answer’s trace and moment, is shown as chosen, and keeps unknown evidence null [C-C7-29] [C-C7-31]', async () => {
    const { conversation, turns, events } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.resolve(answered())
    await settle()
    const id = conversation.snapshot().messages.at(-1)?.id ?? ''

    conversation.rate(id, 'HELPFUL')
    conversation.rate(id, 'HELPFUL')
    expect(conversation.snapshot().feedback).toEqual({ [id]: 'HELPFUL' })
    expect(events.at(-1)).toMatchObject({
      eventType: 'agent_chat_feedback',
      latencyMs: undefined,
      extra: {
        feedback: 'HELPFUL',
        decisionTraceId: 'agent:session-saved:message-1',
        decisionTriggerTimestamp: 900,
        grounded: null,
        evidenceCount: null,
      },
    })
    expect(events.filter((event) => event.eventType === 'agent_chat_feedback')).toHaveLength(1)

    conversation.rate(id, 'MISLEADING')
    expect(conversation.snapshot().feedback[id]).toBe('MISLEADING')
    // A question is not an answer: nothing to rate.
    conversation.rate(conversation.snapshot().messages[0]?.id ?? '', 'ADOPTED')
    expect(events).toHaveLength(3)
  })

  it('continuing a saved session reads the list again, so its count and time move [C-C7-30]', async () => {
    const { conversation, histories, turns, sessionsChanged } = fakeServer()
    conversation.open(SAVED)
    histories[0]?.answer.resolve(STORED)
    await settle()
    conversation.setDraft('接着问')
    conversation.send()
    turns[0]?.resolve(answered())
    await settle()
    expect(turns[0]?.turn.sessionId).toBe('session-saved')
    expect(sessionsChanged()).toBe(1)
  })

  it('offers to read the session back after a busy refusal, and does so', async () => {
    const { conversation, turns, histories } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.reject(new TurnFailure({ kind: 'refused', reason: 'chat_turn_in_progress', status: 429 }))
    await settle()
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({ role: 'notice', review: true })

    conversation.review()
    expect(histories.map((read) => read.sessionId)).toEqual([conversation.snapshot().sessionId])
  })

  it('keeps the pair of a conversation once it has messages', () => {
    const { conversation } = fakeServer()
    conversation.setSymbol('ETH-USDT')
    expect(conversation.snapshot().symbol).toBe('ETH-USDT')
    conversation.setDraft('问')
    conversation.send()
    conversation.setSymbol('SOL-USDT')
    expect(conversation.snapshot().symbol).toBe('ETH-USDT')
  })
})

const TRIAL: RuleTrial = {
  status: 'ADVISORY_PASS',
  engine: 'clickhouse-approximation',
  sampleBars: 1_440,
  unknownBars: 0,
  unknownReasons: [],
  observedDays: 1,
  totalTriggers: 2,
  perDay: 2,
  matchedAt: [1_000, 2_000],
  diagnostics: undefined,
  limitations: ['近似评估'],
}

describe('the local commands', () => {
  it('compiles a rule, then tries it, and keeps the result out of the session [C-C7-34→M59]', async () => {
    const { conversation, compiles, trials, turns, events } = fakeServer()
    conversation.setSymbol('ETH-USDT')
    conversation.setDraft('/rule 5 分钟内上涨超过 2%')
    conversation.send()
    expect(compiles[0]?.request).toEqual({ symbol: 'ETH-USDT', rule: '5 分钟内上涨超过 2%' })
    expect(conversation.snapshot().running?.kind).toBe('rule')
    expect(conversation.snapshot().messages).toMatchObject([
      { role: 'user', text: '/rule 5 分钟内上涨超过 2%' },
      { role: 'rule', compiled: undefined, trial: undefined },
    ])

    compiles[0]?.answer.resolve('{"name":"rise"}')
    await settle()
    expect(trials[0]?.compiled).toBe('{"name":"rise"}')
    trials[0]?.answer.resolve(TRIAL)
    await settle()
    expect(conversation.snapshot().running).toBeUndefined()
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({
      role: 'rule',
      compiled: '{"name":"rise"}',
      trial: TRIAL,
      failure: undefined,
    })
    expect(turns).toHaveLength(0)
    expect(events).toHaveLength(0)
  })

  it('keeps the compiled rule when only the trial fails', async () => {
    const { conversation, compiles, trials } = fakeServer()
    conversation.setDraft('/rule 放量')
    conversation.send()
    compiles[0]?.answer.resolve('{}')
    await settle()
    trials[0]?.answer.reject(
      new ApiError({ kind: 'server', endpoint: 'POST /cognition/cep/dryrun', status: 503, message: 'down' }),
    )
    await settle()
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({
      compiled: '{}',
      failure: '近似评估失败：服务内部错误',
    })
  })

  it('replays without a trade at the moment written (local time, sent as UTC), or now', async () => {
    const { conversation, replays } = fakeServer()
    conversation.setDraft('/replay 0xabc 2026-10-21 11:35')
    conversation.send()
    const local = new Date(2026, 9, 21, 11, 35).getTime()
    expect(replays[0]?.request).toEqual({
      symbol: 'BTC-USDT',
      targetTime: new Date(local).toISOString().slice(0, 19).replace('T', ' '),
      txHash: '0xabc',
    })
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({ role: 'replay', targetAt: local })
    replays[0]?.answer.reject(new RangeError('too long'))
    await settle()
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({
      failure: '反事实回放失败：输入超出服务端允许的长度',
    })

    conversation.setDraft('/replay 0xdef')
    conversation.send()
    expect(replays[1]?.request.targetTime).toBe('1970-01-01 00:00:01')
  })

  it('explains a command written wrong and keeps it in the composer', () => {
    const { conversation, compiles, replays } = fakeServer()
    conversation.setDraft('/rule')
    conversation.send()
    conversation.setDraft('/replay 0xabc 昨天')
    conversation.send()
    expect(compiles).toHaveLength(0)
    expect(replays).toHaveLength(0)
    expect(conversation.snapshot().draft).toBe('/replay 0xabc 昨天')
    expect(conversation.snapshot().messages).toMatchObject([
      { role: 'notice', text: '请在 /rule 后写出规则，例如：/rule 5 分钟内上涨超过 2% 且成交量至少 2 倍' },
      { role: 'notice', text: '时间写成「年-月-日 时:分」，例如 2026-10-21 11:35' },
    ])
  })

  it('stopping a command says so on its result', async () => {
    const { conversation, compiles } = fakeServer()
    conversation.setDraft('/rule 放量')
    conversation.send()
    conversation.stop()
    compiles[0]?.answer.reject(
      new ApiError({ kind: 'aborted', endpoint: 'POST /cognition/cep/compile', message: 'aborted' }),
    )
    await settle()
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({ failure: '规则编译失败：已停止' })
    expect(conversation.snapshot().running).toBeUndefined()
  })
})

describe('checking a conversation against the server', () => {
  it('keeps what is shown when the server never saved the session: it answers an empty list', async () => {
    const { conversation, turns, histories } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.reject(new TurnFailure({ kind: 'refused', reason: 'chat_turn_in_progress', status: 429 }))
    await settle()

    conversation.review()
    expect(conversation.snapshot()).toMatchObject({ history: 'loading', sessionConfirmed: false })
    expect(conversation.snapshot().messages).toHaveLength(2)
    histories[0]?.answer.resolve([])
    await settle()

    expect(conversation.snapshot()).toMatchObject({ history: 'idle', sessionConfirmed: false })
    expect(conversation.snapshot().messages.map((message) => message.role)).toEqual(['user', 'notice', 'notice'])
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({ text: '服务端没有保存这个会话的任何记录。' })
    expect(sendBlocker(conversation.snapshot())).toBeUndefined()
  })

  it('a check the service cannot answer keeps the conversation and says so (the facade answers 503)', async () => {
    const { conversation, turns, histories } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.reject(new TurnFailure({ kind: 'interrupted', reason: 'network' }))
    await settle()

    conversation.review()
    histories[0]?.answer.reject(
      new ApiError({ kind: 'server', endpoint: 'GET /cognition/chat/sessions/x/messages', code: 503, message: 'down' }),
    )
    await settle()

    expect(conversation.snapshot()).toMatchObject({ history: 'idle', sessionConfirmed: false })
    expect(conversation.snapshot().messages).toHaveLength(3)
    expect(conversation.snapshot().messages.at(-1)).toMatchObject({
      role: 'notice',
      tone: 'warning',
      text: '核对失败（服务内部错误），当前内容保留，可稍后再试。',
      review: true,
    })
    expect(sendBlocker(conversation.snapshot())).toBeUndefined()
  })

  it('replaces what is shown by what the server saved, when it saved anything', async () => {
    const { conversation, turns, histories } = fakeServer()
    conversation.setDraft('问')
    conversation.send()
    turns[0]?.reject(new TurnFailure({ kind: 'interrupted', reason: 'network' }))
    await settle()
    conversation.review()
    histories[0]?.answer.resolve(STORED)
    await settle()
    expect(conversation.snapshot()).toMatchObject({ history: 'idle', sessionConfirmed: true })
    expect(conversation.snapshot().messages).toHaveLength(3)
    expect(conversation.snapshot().messages[0]).toMatchObject({ role: 'user', text: '旧问题' })
  })
})
