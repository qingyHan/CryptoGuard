import { describe, expect, it } from 'vitest'

import { copilotLaunchOf } from '@/domains/cognition/model/launch'
import { TurnFailure, type AgentReply, type ChatTurn } from '@/domains/cognition'
import { createConversation } from '@/pages/copilot/conversation'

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

/** A server whose turns the test settles one by one. */
function fakeServer() {
  const turns: { turn: ChatTurn; resolve: (reply: AgentReply) => void; reject: (error: unknown) => void }[] = []
  const ask = (turn: ChatTurn): Promise<AgentReply> =>
    new Promise((resolve, reject) => {
      turns.push({ turn, resolve, reject })
      turn.signal.addEventListener('abort', () => {
        reject(new TurnFailure({ kind: 'stopped', reason: 'chat_stream_aborted' }))
      })
    })
  let id = 0
  const conversation = createConversation({ ask, now: () => 1_000, newId: () => `id-${String((id += 1))}` })
  return { conversation, turns }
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
