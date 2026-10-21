/**
 * The investigation conversation of a workspace: one per signed-in tab, owned by the workspace shell so
 * that a turn in flight survives moving between pages. It holds the session, the subject it was opened
 * for, the messages of this visit, the draft and the progress of the turn under way; React reads it as an
 * external store. The server keeps the conversation itself; nothing here is written to storage.
 *
 * A question handed over by a page is only put in the composer, never sent. While a turn runs, a new
 * subject waits to be confirmed rather than replacing the conversation.
 */
import {
  progressAfter,
  progressStart,
  refusalText,
  TurnFailure,
  type AgentReply,
  type ChatTurn,
  type CopilotLaunch,
  type TurnFailureKind,
  type TurnProgress,
} from '@/domains/cognition'

export type Message =
  | { id: string; role: 'user'; text: string; at: number }
  | { id: string; role: 'agent'; reply: AgentReply; at: number }
  /** What the conversation says about itself: a stopped, refused or broken turn. */
  | { id: string; role: 'notice'; tone: 'info' | 'warning'; text: string; at: number }

export interface Running {
  startedAt: number
  progress: TurnProgress
}

interface ConversationSnapshot {
  /** The subject the conversation was opened for; none before any page handed one over. */
  context: CopilotLaunch | undefined
  /** A subject handed over while the conversation was busy or had messages, waiting to be confirmed. */
  pending: CopilotLaunch | undefined
  sessionId: string
  /** The server has confirmed the session (its `session` event or an answer). */
  sessionConfirmed: boolean
  messages: readonly Message[]
  draft: string
  /** The turn under way, if any. */
  running: Running | undefined
}

export interface ConversationDependencies {
  /** Runs one turn on the server. */
  ask: (turn: ChatTurn) => Promise<AgentReply>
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
  /** Sends the draft as the next turn; nothing happens while a turn runs or the draft is blank. */
  send: () => void
  /** Stops receiving the turn under way. */
  stop: () => void
  /** Starts a new conversation about the same subject; refused while a turn runs. */
  restart: () => void
  /** Stops receiving and forgets every listener: the workspace closed. */
  dispose: () => void
}

const DEFAULT_SYMBOL = 'BTC-USDT'

interface NoticeText {
  tone: 'info' | 'warning'
  text: string
  /** Nothing ran on the server: the question goes back into the composer. */
  restoreDraft: boolean
}

const NOTICES: Readonly<Record<TurnFailureKind, (failure: TurnFailure) => NoticeText>> = {
  stopped: () => ({
    tone: 'info',
    text: '已停止接收本次研判。服务端是否已停止或已保存结果尚未确认，请稍后核对会话记录后再决定是否重试。',
    restoreDraft: false,
  }),
  refused: (failure) => {
    const wait = failure.retryAfterSeconds === undefined ? '' : `，约 ${String(failure.retryAfterSeconds)} 秒后可重试`
    return {
      tone: 'warning',
      text: `${refusalText(failure)}${wait}。这次提问没有执行，问题已放回输入框。`,
      restoreDraft: true,
    }
  },
  interrupted: (failure) => ({
    tone: 'warning',
    text: `推理流已中断（${failure.reason}）。服务端可能仍在完成并保存这一轮研判，请稍后核对会话记录，再决定是否重试。`,
    restoreDraft: false,
  }),
  failed: (failure) => ({
    tone: 'warning',
    text: `研判服务报告这一轮失败（${failure.reason}），没有可确认的结论。`,
    restoreDraft: false,
  }),
  unavailable: () => ({
    tone: 'warning',
    text: '研判服务暂不可用，这次提问没有得到可确认的结论。',
    restoreDraft: false,
  }),
}

export function createConversation(dependencies: ConversationDependencies): Conversation {
  const now = dependencies.now ?? Date.now
  const newId = dependencies.newId ?? (() => crypto.randomUUID())
  const newSession = (): string => `session-${newId()}`

  let state: ConversationSnapshot = {
    context: undefined,
    pending: undefined,
    sessionId: newSession(),
    sessionConfirmed: false,
    messages: [],
    draft: '',
    running: undefined,
  }
  const listeners = new Set<() => void>()
  let inFlight: AbortController | undefined

  const set = (next: Partial<ConversationSnapshot>): void => {
    state = { ...state, ...next }
    for (const listener of listeners) listener()
  }
  const appended = (message: Message): readonly Message[] => [...state.messages, message]

  /** A fresh conversation about `context`, its question in the composer. */
  const begin = (context: CopilotLaunch | undefined, draft: string): void => {
    set({
      context,
      pending: undefined,
      sessionId: newSession(),
      sessionConfirmed: false,
      messages: [],
      draft,
      running: undefined,
    })
  }

  const send = (): void => {
    const text = state.draft.trim()
    if (text === '' || state.running !== undefined) return
    const controller = new AbortController()
    inFlight = controller
    const sessionId = state.sessionId
    set({
      messages: appended({ id: `user-${newId()}`, role: 'user', text, at: now() }),
      draft: '',
      running: { startedAt: now(), progress: progressStart },
    })
    // Every update below first checks that this turn is still the conversation's: a new conversation
    // started after a stop must not receive the late end of the old turn.
    const current = (): boolean => inFlight === controller && state.sessionId === sessionId
    const turn = async (): Promise<void> => {
      try {
        const reply = await dependencies.ask({
          sessionId,
          requestId: newId(),
          symbol: state.context?.symbol ?? DEFAULT_SYMBOL,
          message: text,
          signal: controller.signal,
          onEvent: (event) => {
            if (!current() || state.running === undefined) return
            set({
              running: { ...state.running, progress: progressAfter(state.running.progress, event) },
              ...(event.type === 'session' ? { sessionConfirmed: true } : {}),
            })
          },
        })
        if (!current()) return
        set({
          messages: appended({ id: `agent-${newId()}`, role: 'agent', reply, at: now() }),
          sessionConfirmed: true,
          running: undefined,
        })
      } catch (error) {
        if (!current()) return
        const failure =
          error instanceof TurnFailure
            ? error
            : new TurnFailure({ kind: 'interrupted', reason: 'unexpected' }, { cause: error })
        const notice = NOTICES[failure.kind](failure)
        set({
          messages: appended({
            id: `notice-${newId()}`,
            role: 'notice',
            tone: notice.tone,
            text: notice.text,
            at: now(),
          }),
          running: undefined,
          ...(notice.restoreDraft && state.draft === '' ? { draft: text } : {}),
        })
      } finally {
        if (inFlight === controller) inFlight = undefined
      }
    }
    void turn()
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
      if (state.running === undefined && state.messages.length === 0)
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
    send,
    stop: () => {
      inFlight?.abort()
    },
    restart: () => {
      if (state.running !== undefined) return
      begin(state.context, '')
    },
    dispose: () => {
      inFlight?.abort()
      listeners.clear()
    },
  }
}
