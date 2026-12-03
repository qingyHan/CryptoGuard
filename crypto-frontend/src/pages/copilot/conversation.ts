/**
 * The investigation conversation of a workspace: one per signed-in tab, owned by the workspace shell so
 * that a turn in flight survives moving between pages, and shown both in the evidence dock and on the
 * investigation page. It holds the session, the subject it was opened for, the messages, the draft, the
 * turn under way and the saved conversation being read back; React reads it as an external store. The
 * server keeps the conversation itself; only the draft is kept here, per account.
 *
 * A question handed over by a page is only put in the composer, never sent. While a turn runs, a new
 * subject waits to be confirmed rather than replacing the conversation, and no other session can be
 * opened, started or deleted.
 */
import {
  chatFeedbackEvent,
  chatResponseEvent,
  commandOf,
  progressAfter,
  progressStart,
  refusalText,
  TURN_DEADLINE_EXCEEDED,
  TurnFailure,
  utcSecondText,
  type AgentReply,
  type AnswerFeedback,
  type ChatSession,
  type ChatTurn,
  type CopilotLaunch,
  type KpiEvent,
  type Replay,
  type RuleTrial,
  type StoredMessage,
  type TurnFailureKind,
  type TurnProgress,
} from '@/domains/cognition'
import { ApiError, refusalText as requestRefusalText } from '@/shared/lib/errors'

export type Message =
  | { id: string; role: 'user'; text: string; at: number }
  /** A server answer: `live` when it arrived in this visit (its steps without inputs and outputs). */
  | { id: string; role: 'agent'; reply: AgentReply; at: number; live: boolean }
  /** What the conversation says about itself; `review` offers to read the session back from the server. */
  | { id: string; role: 'notice'; tone: 'info' | 'warning'; text: string; at: number; review: boolean }
  /** `/rule`: worked out here, not saved with the session. */
  | {
      id: string
      role: 'rule'
      at: number
      rule: string
      compiled: string | undefined
      trial: RuleTrial | undefined
      failure: string | undefined
    }
  /** `/replay`: worked out here, not saved with the session. */
  | {
      id: string
      role: 'replay'
      at: number
      txHash: string
      /** The moment asked about, epoch ms (sent as UTC). */
      targetAt: number
      replay: Replay | undefined
      failure: string | undefined
    }

export interface Running {
  kind: 'turn' | 'rule' | 'replay'
  startedAt: number
  progress: TurnProgress
}

/** Reading a saved conversation back. */
type HistoryState = 'idle' | 'loading' | 'failed'

interface ConversationSnapshot {
  /** The subject the conversation was opened for; none before any page handed one over. */
  context: CopilotLaunch | undefined
  /** A subject handed over while the conversation was busy or had messages, waiting to be confirmed. */
  pending: CopilotLaunch | undefined
  sessionId: string
  /** The server has confirmed the session (its `session` event, an answer, or it was opened from the list). */
  sessionConfirmed: boolean
  /** The pair the questions are about. */
  symbol: string
  messages: readonly Message[]
  draft: string
  /** The turn or local command under way, if any. */
  running: Running | undefined
  history: HistoryState
  /** Sessions whose deletion was asked and not yet answered. */
  deleting: readonly string[]
  /** The reader's verdict on each answer, by message id. */
  feedback: Readonly<Record<string, AnswerFeedback>>
  /** The outcome of the last deletion, for the session list to show. */
  sessionNotice: { tone: 'positive' | 'warning'; text: string } | undefined
}

export interface ConversationDependencies {
  /** Runs one turn on the server. */
  ask: (turn: ChatTurn) => Promise<AgentReply>
  /** Reads a saved conversation's messages. */
  history: (sessionId: string) => Promise<StoredMessage[]>
  compileRule: (request: { symbol: string; rule: string; signal: AbortSignal }) => Promise<string>
  tryRule: (request: { compiled: string; signal: AbortSignal }) => Promise<RuleTrial>
  replay: (request: {
    request: { symbol: string; targetTime: string; txHash: string }
    signal: AbortSignal
  }) => Promise<Replay>
  /** Whether the server confirmed the deletion. */
  deleteSession: (sessionId: string) => Promise<boolean>
  /** Records a usage event; never fails. */
  record: (event: KpiEvent) => void
  /** The saved conversations changed on the server (a turn ended, or one was deleted). */
  sessionsChanged: () => void
  /** Where the reader's unsent draft is kept, when it can be kept for this account. */
  drafts?: { read: () => string; write: (text: string) => void }
  now?: () => number
  /** A fresh random id. */
  newId?: () => string
}

export interface Conversation {
  snapshot: () => ConversationSnapshot
  subscribe: (listener: () => void) => () => void
  /** A page hands over a subject (see the module comment). */
  offer: (launch: CopilotLaunch) => void
  /** Starts a new conversation about the waiting subject; refused while a turn runs. */
  acceptPending: () => void
  dismissPending: () => void
  setDraft: (text: string) => void
  /** The pair of a conversation that has no messages yet. */
  setSymbol: (symbol: string) => void
  /** Sends the draft as the next turn, or runs it as a local command; see `canSend`. */
  send: () => void
  /** Stops receiving the turn under way. */
  stop: () => void
  /** Starts a new conversation about the same subject; refused while a turn runs. */
  restart: () => void
  /** Opens a saved conversation and reads its messages back; refused while a turn runs. */
  open: (session: Pick<ChatSession, 'sessionId' | 'symbol'>) => void
  /** Reads the current conversation back from the server (after a failure, a stop or a refusal). */
  review: () => void
  /** Deletes a saved conversation; refused while a turn runs. */
  remove: (sessionId: string) => Promise<void>
  /** The reader's verdict on a server answer. */
  rate: (messageId: string, feedback: AnswerFeedback) => void
  /** Stops receiving and forgets every listener: the workspace closed. */
  dispose: () => void
}

const DEFAULT_SYMBOL = 'BTC-USDT'

/** Why the composer cannot send now, or undefined when it can. */
export function sendBlocker(state: ConversationSnapshot): string | undefined {
  if (state.running !== undefined) return '研判进行中'
  if (state.history === 'loading') return '读取历史中'
  if (state.history === 'failed') return '历史消息未读取成功，请重新读取或开始新对话'
  if (state.deleting.includes(state.sessionId)) return '当前会话正在删除'
  return undefined
}

interface NoticeText {
  tone: 'info' | 'warning'
  text: string
  /** Nothing ran on the server: the question goes back into the composer. */
  restoreDraft: boolean
  /** The server may hold more than this visit shows: offer to read the session back. */
  review: boolean
}

const NOTICES: Readonly<Record<TurnFailureKind, (failure: TurnFailure) => NoticeText>> = {
  stopped: () => ({
    tone: 'info',
    text: '已停止接收本次研判。服务端是否已停止或已保存结果尚未确认，请核对会话记录后再决定是否重试。',
    restoreDraft: false,
    review: true,
  }),
  refused: (failure) => {
    const wait = failure.retryAfterSeconds === undefined ? '' : `，约 ${String(failure.retryAfterSeconds)} 秒后可重试`
    return {
      tone: 'warning',
      text: `${refusalText(failure)}${wait}。这次提问没有执行，问题已放回输入框。`,
      restoreDraft: true,
      review: failure.status === 409 || failure.status === 429,
    }
  },
  interrupted: (failure) => ({
    tone: 'warning',
    text: `推理流已中断（${failure.reason}）。服务端可能仍在完成并保存这一轮研判，请核对会话记录后再决定是否重试。`,
    restoreDraft: false,
    review: true,
  }),
  failed: (failure) => ({
    tone: 'warning',
    text:
      failure.reason === TURN_DEADLINE_EXCEEDED
        ? '本轮研判超过等待时限，没有可确认的结论。'
        : `研判服务报告这一轮失败（${failure.reason}），没有可确认的结论。`,
    restoreDraft: false,
    review: false,
  }),
  unavailable: () => ({
    tone: 'warning',
    text: '研判服务暂不可用，这次提问没有得到可确认的结论。',
    restoreDraft: false,
    review: false,
  }),
}

/** Why a local command failed, in words. */
function commandFailureOf(error: unknown): string {
  if (error instanceof RangeError) return '输入超出服务端允许的长度'
  if (error instanceof ApiError && error.kind === 'aborted') return '已停止'
  return requestRefusalText(error)
}

export function createConversation(dependencies: ConversationDependencies): Conversation {
  const now = dependencies.now ?? Date.now
  const newId = dependencies.newId ?? (() => crypto.randomUUID())
  const newSession = (): string => `session-${newId()}`
  const drafts = dependencies.drafts

  let state: ConversationSnapshot = {
    context: undefined,
    pending: undefined,
    sessionId: newSession(),
    sessionConfirmed: false,
    symbol: DEFAULT_SYMBOL,
    messages: [],
    draft: drafts?.read() ?? '',
    running: undefined,
    history: 'idle',
    deleting: [],
    feedback: {},
    sessionNotice: undefined,
  }
  const listeners = new Set<() => void>()
  let inFlight: AbortController | undefined
  // Every read of a saved conversation takes a number; an answer to an older one is dropped.
  let historyRevision = 0

  const set = (next: Partial<ConversationSnapshot>): void => {
    state = { ...state, ...next }
    if (next.draft !== undefined) drafts?.write(next.draft)
    for (const listener of listeners) listener()
  }
  const appended = (message: Message): readonly Message[] => [...state.messages, message]
  const replaced = (id: string, update: (message: Message) => Message): readonly Message[] =>
    state.messages.map((message) => (message.id === id ? update(message) : message))

  /** A fresh conversation about `context`, its question in the composer. */
  const begin = (context: CopilotLaunch | undefined, draft: string): void => {
    historyRevision += 1
    set({
      context,
      pending: undefined,
      sessionId: newSession(),
      sessionConfirmed: false,
      symbol: context?.symbol ?? state.symbol,
      messages: [],
      draft,
      running: undefined,
      history: 'idle',
      feedback: {},
    })
  }

  const notice = (text: string, tone: 'info' | 'warning', review = false): Message => ({
    id: `notice-${newId()}`,
    role: 'notice',
    tone,
    text,
    at: now(),
    review,
  })

  const messageOf = (stored: StoredMessage, index: number): Message => {
    if (stored.role === 'agent') {
      const { reply } = stored
      return {
        id: reply.messageId ?? `stored-${String(index)}`,
        role: 'agent',
        reply,
        at: reply.createdAt ?? now(),
        live: false,
      }
    }
    const id = stored.messageId ?? `stored-${String(index)}`
    const at = stored.at ?? now()
    return stored.role === 'user'
      ? { id, role: 'user', text: stored.text, at }
      : { id, role: 'notice', tone: 'info', text: stored.text, at, review: false }
  }

  /**
   * Reads `sessionId` back from the server. Checking the current conversation (`checking`) keeps what is
   * shown until the server's record arrives, and a session the server never saved is said as such.
   */
  const readHistory = (sessionId: string, checking: boolean): void => {
    historyRevision += 1
    const revision = historyRevision
    set(checking ? { history: 'loading' } : { history: 'loading', messages: [] })
    const read = async (): Promise<void> => {
      try {
        const stored = await dependencies.history(sessionId)
        if (revision !== historyRevision) return
        // The sidecar answers an empty list for a session it never saved (a refused or broken first
        // turn): checking such a session keeps what is shown and says so.
        if (checking && stored.length === 0) {
          set({ history: 'idle', messages: appended(notice('服务端没有保存这个会话的任何记录。', 'info')) })
          return
        }
        set({ messages: stored.map(messageOf), history: 'idle', sessionConfirmed: true })
      } catch (error) {
        if (revision !== historyRevision) return
        // A failed check keeps the conversation usable; a saved conversation that cannot be read is not
        // an empty one, so opening it from the list blocks sending until it is read.
        if (checking) {
          set({
            history: 'idle',
            messages: appended(
              notice(`核对失败（${requestRefusalText(error)}），当前内容保留，可稍后再试。`, 'warning', true),
            ),
          })
        } else set({ history: 'failed' })
      }
    }
    void read()
  }

  /**
   * Runs `work` as the conversation's task under way, after showing `opening` (the question, and the
   * result a local command fills in) in one change; `current` says whether the task still is the
   * conversation's.
   */
  const run = (
    kind: Running['kind'],
    opening: readonly Message[],
    work: (signal: AbortSignal, current: () => boolean) => Promise<void>,
  ): void => {
    const controller = new AbortController()
    inFlight = controller
    const sessionId = state.sessionId
    set({
      messages: [...state.messages, ...opening],
      draft: '',
      running: { kind, startedAt: now(), progress: progressStart },
    })
    // A new conversation started after a stop must not receive the late end of the old task.
    const current = (): boolean => inFlight === controller && state.sessionId === sessionId
    const task = async (): Promise<void> => {
      try {
        await work(controller.signal, current)
      } finally {
        if (inFlight === controller) inFlight = undefined
      }
    }
    void task()
  }

  const runTurn = (asked: Message, text: string): void => {
    const sessionId = state.sessionId
    const symbol = state.symbol
    const subject = state.context
    run('turn', [asked], async (signal, current) => {
      const startedAt = now()
      try {
        const reply = await dependencies.ask({
          sessionId,
          requestId: newId(),
          symbol,
          message: text,
          context:
            subject === undefined
              ? undefined
              : { kind: subject.kind, alertId: subject.alertId, evidenceNodeIds: subject.evidenceNodeIds },
          signal,
          onEvent: (event) => {
            if (!current() || state.running === undefined) return
            set({
              running: { ...state.running, progress: progressAfter(state.running.progress, event) },
              ...(event.type === 'session' ? { sessionConfirmed: true } : {}),
            })
          },
        })
        if (!current()) return
        const receivedAt = now()
        set({
          messages: appended({ id: `agent-${newId()}`, role: 'agent', reply, at: receivedAt, live: true }),
          sessionConfirmed: true,
          running: undefined,
        })
        dependencies.record(
          chatResponseEvent(
            { reply, sessionId, receivedAt, symbol, alertId: state.context?.alertId },
            receivedAt - startedAt,
          ),
        )
        dependencies.sessionsChanged()
      } catch (error) {
        if (!current()) return
        const failure =
          error instanceof TurnFailure
            ? error
            : new TurnFailure({ kind: 'interrupted', reason: 'unexpected' }, { cause: error })
        const said = NOTICES[failure.kind](failure)
        set({
          messages: appended(notice(said.text, said.tone, said.review)),
          running: undefined,
          ...(said.restoreDraft && state.draft === '' ? { draft: text } : {}),
        })
        // A stopped or broken turn may still have been saved.
        if (failure.kind === 'stopped' || failure.kind === 'interrupted') dependencies.sessionsChanged()
      }
    })
  }

  const runRule = (asked: Message, rule: string): void => {
    const id = `rule-${newId()}`
    const symbol = state.symbol
    const result: Message = {
      id,
      role: 'rule',
      at: now(),
      rule,
      compiled: undefined,
      trial: undefined,
      failure: undefined,
    }
    const update = (fields: { compiled?: string; trial?: RuleTrial; failure?: string }): void => {
      set({ messages: replaced(id, (message) => (message.role === 'rule' ? { ...message, ...fields } : message)) })
    }
    run('rule', [asked, result], async (signal, current) => {
      let compiled: string | undefined
      try {
        compiled = await dependencies.compileRule({ symbol, rule, signal })
        if (!current()) return
        update({ compiled })
        const trial = await dependencies.tryRule({ compiled, signal })
        if (!current()) return
        update({ trial })
      } catch (error) {
        if (!current()) return
        update({ failure: `${compiled === undefined ? '规则编译失败' : '近似评估失败'}：${commandFailureOf(error)}` })
      }
      set({ running: undefined })
    })
  }

  const runReplay = (asked: Message, txHash: string, at: number | undefined): void => {
    const id = `replay-${newId()}`
    const targetAt = at ?? now()
    const symbol = state.symbol
    const result: Message = {
      id,
      role: 'replay',
      at: now(),
      txHash,
      targetAt,
      replay: undefined,
      failure: undefined,
    }
    run('replay', [asked, result], async (signal, current) => {
      let fields: { replay?: Replay; failure?: string }
      try {
        fields = {
          replay: await dependencies.replay({
            request: { symbol, targetTime: utcSecondText(targetAt), txHash },
            signal,
          }),
        }
      } catch (error) {
        fields = { failure: `反事实回放失败：${commandFailureOf(error)}` }
      }
      if (!current()) return
      set({
        messages: replaced(id, (message) => (message.role === 'replay' ? { ...message, ...fields } : message)),
        running: undefined,
      })
    })
  }

  const send = (): void => {
    const text = state.draft.trim()
    if (text === '' || sendBlocker(state) !== undefined) return
    const command = commandOf(text)
    if (command?.kind === 'invalid') {
      set({ messages: appended(notice(command.reason, 'info')) })
      return
    }
    const asked: Message = { id: `user-${newId()}`, role: 'user', text, at: now() }
    if (command === undefined) runTurn(asked, text)
    else if (command.kind === 'rule') runRule(asked, command.text)
    else runReplay(asked, command.txHash, command.at)
  }

  const remove = async (sessionId: string): Promise<void> => {
    if (state.deleting.includes(sessionId)) return
    // Asked again when the confirmation returns: a turn may have started meanwhile.
    if (state.running !== undefined) {
      set({ sessionNotice: { tone: 'warning', text: '研判进行中，会话没有删除。' } })
      return
    }
    set({ deleting: [...state.deleting, sessionId], sessionNotice: undefined })
    let outcome: ConversationSnapshot['sessionNotice']
    let deleted = false
    try {
      deleted = await dependencies.deleteSession(sessionId)
      outcome = deleted
        ? { tone: 'positive', text: '会话已删除。' }
        : { tone: 'warning', text: '服务端未确认删除，会话内容已保留，请核对历史列表。' }
    } catch (error) {
      outcome = {
        tone: 'warning',
        text:
          error instanceof ApiError && error.status === 409
            ? '该会话有研判在进行，没有删除。'
            : `删除失败（${requestRefusalText(error)}），会话内容已保留。`,
      }
    }
    set({ deleting: state.deleting.filter((id) => id !== sessionId), sessionNotice: outcome })
    if (deleted && state.sessionId === sessionId && state.running === undefined) begin(state.context, state.draft)
    dependencies.sessionsChanged()
  }

  return {
    snapshot: () => state,
    subscribe: (listener) => {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
    offer: (launch) => {
      if (state.running === undefined && state.messages.length === 0 && state.history !== 'loading')
        begin(launch, launch.initialMessage === '' ? state.draft : launch.initialMessage)
      else set({ pending: launch })
    },
    acceptPending: () => {
      if (state.running !== undefined || state.pending === undefined) return
      begin(state.pending, state.pending.initialMessage)
    },
    dismissPending: () => {
      set({ pending: undefined })
    },
    setDraft: (draft) => {
      set({ draft })
    },
    setSymbol: (symbol) => {
      if (state.messages.length > 0 || state.running !== undefined) return
      set({ symbol })
    },
    send,
    stop: () => {
      inFlight?.abort()
    },
    restart: () => {
      if (state.running !== undefined) return
      begin(state.context, '')
    },
    open: (session) => {
      if (state.running !== undefined || state.deleting.includes(session.sessionId)) return
      set({
        context: undefined,
        sessionId: session.sessionId,
        sessionConfirmed: true,
        symbol: session.symbol ?? state.symbol,
        feedback: {},
      })
      readHistory(session.sessionId, false)
    },
    review: () => {
      if (state.running !== undefined) return
      readHistory(state.sessionId, true)
    },
    remove,
    rate: (messageId, feedback) => {
      const message = state.messages.find((item) => item.id === messageId)
      if (message?.role !== 'agent' || state.feedback[messageId] === feedback) return
      set({ feedback: { ...state.feedback, [messageId]: feedback } })
      dependencies.record(
        chatFeedbackEvent(
          {
            reply: message.reply,
            sessionId: state.sessionId,
            receivedAt: message.at,
            symbol: state.symbol,
            alertId: state.context?.alertId,
          },
          feedback,
          now(),
        ),
      )
    },
    dispose: () => {
      historyRevision += 1
      inFlight?.abort()
      listeners.clear()
    },
  }
}
