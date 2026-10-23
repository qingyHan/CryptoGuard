import { ArrowSquareOutIcon } from '@phosphor-icons/react/dist/csr/ArrowSquareOut'
import { CopyIcon } from '@phosphor-icons/react/dist/csr/Copy'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { lazy, Suspense, useEffect, useId, useRef, useState, useSyncExternalStore, type KeyboardEvent } from 'react'

import type { CopilotLaunch } from '@/domains/cognition'
import { Button, Notice } from '@/shared/ui'

import { sendBlocker, type Conversation } from './conversation'

const loadMessages = () => import('./MessageList')
const MessageList = lazy(() => loadMessages().then((module) => ({ default: module.MessageList })))

/** What the conversation is about, as handed over by a page. */
function ContextBanner({ context }: { context: CopilotLaunch }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-1 rounded-control bg-ink-2 px-3 py-2 text-xs text-text-2">
      <p className="flex flex-wrap items-center gap-x-2 gap-y-1">
        <span className="font-semibold text-text-1">{context.label}</span>
        <span className="tabular">{context.symbol}</span>
        {context.alertId !== undefined && <span>预警 {context.alertId}</span>}
        {context.at !== undefined && (
          <span>时刻 {new Date(context.at).toLocaleString('zh-CN', { hour12: false })}</span>
        )}
      </p>
      {context.evidenceNodeIds.length > 0 && (
        <details>
          <summary className="cursor-pointer">
            携带 {context.evidenceNodeIds.length} 个证据节点（以文本形式附在问题里）
          </summary>
          <ul className="mt-1 flex flex-col gap-0.5 font-mono break-all">
            {context.evidenceNodeIds.map((id) => (
              <li key={id}>{id}</li>
            ))}
          </ul>
        </details>
      )}
    </div>
  )
}

/** Starting points: each only fills the composer. */
const STARTERS = [
  {
    title: '深度行情诊断',
    detail: '结合 K 线、预警、套利、资金费率与模型特征给出只读判断',
    text: '请查询项目内证据，诊断当前交易对的行情与预警，并说明证据是否充分。',
  },
  {
    title: '自然语言规则',
    detail: '/rule 把一句话编译为 CEP 规则，在近期 K 线上试算',
    text: '/rule ',
  },
  {
    title: '反事实回放',
    detail: '/replay 剔除一笔巨鲸交易，看价格与 RSI 会怎样走',
    text: '/replay ',
  },
] as const

function Welcome({ onPick }: { onPick: (text: string) => void }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-3">
      <p className="text-sm text-text-2">
        提出一个问题，研判会先查询项目内的行情、预警、套利与模型证据，再给出只读判断；每个结论都附可核对的证据。问题不会自动发送。
      </p>
      <ul className="grid gap-2 sm:grid-cols-3">
        {STARTERS.map((starter) => (
          <li key={starter.title}>
            <button
              type="button"
              onClick={() => {
                onPick(starter.text)
              }}
              className="flex h-full w-full flex-col gap-1 rounded-control border border-rule p-3 text-left transition-colors duration-150 ease-out hover:border-brand/60 hover:bg-ink-2"
            >
              <span className="text-sm font-medium text-text-1">{starter.title}</span>
              <span className="text-xs text-text-2">{starter.detail}</span>
            </button>
          </li>
        ))}
      </ul>
    </div>
  )
}

/** `session-1234…abcd`: long ids shortened for the eye; the full id is copied. */
const shortId = (id: string): string => (id.length > 16 ? `${id.slice(0, 8)}…${id.slice(-4)}` : id)

function SessionIdChip({ sessionId, confirmed }: { sessionId: string; confirmed: boolean }): React.JSX.Element {
  const [copy, setCopy] = useState<'idle' | 'copied' | 'failed'>('idle')
  const [copiedFor, setCopiedFor] = useState(sessionId)
  if (copiedFor !== sessionId) {
    setCopiedFor(sessionId)
    setCopy('idle')
  }
  const copyId = async (): Promise<void> => {
    try {
      await navigator.clipboard.writeText(sessionId)
      setCopy('copied')
    } catch {
      setCopy('failed')
    }
  }
  return (
    <span className="flex min-w-0 items-center gap-1 text-xs text-text-3">
      会话 ID
      <span className="font-mono text-text-2" title={sessionId}>
        {copy === 'failed' ? sessionId : shortId(sessionId)}
      </span>
      {!confirmed && <span>（未保存）</span>}
      <button
        type="button"
        aria-label="复制会话 ID"
        onClick={() => {
          void copyId()
        }}
        className="grid size-6 place-items-center rounded-control hover:bg-ink-2 hover:text-text-1"
      >
        <CopyIcon size={14} aria-hidden="true" />
      </button>
      <output className="sr-only sm:not-sr-only">
        {copy === 'copied' ? '已复制' : copy === 'failed' ? '无法自动复制，请手动选择' : ''}
      </output>
    </span>
  )
}

const SYMBOLS = ['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT']

const COMMANDS = [
  { command: '/rule ', detail: '把一句话编译为 CEP 规则并在近期 K 线上试算' },
  { command: '/replay ', detail: '剔除一笔交易（哈希），可再写本地时间，看反事实走势' },
] as const

export interface ConversationPanelProps {
  conversation: Conversation
  /** Opens the conversation on the investigation page; offered in the dock. */
  onOpenPage?: () => void
}

/** The investigation conversation: its subject, the messages, the turn under way and the composer. */
export function ConversationPanel({ conversation, onOpenPage }: ConversationPanelProps): React.JSX.Element {
  const state = useSyncExternalStore(conversation.subscribe, conversation.snapshot)
  const busy = state.running !== undefined
  const blocker = sendBlocker(state)
  const composerId = useId()
  const symbolId = useId()
  const end = useRef<HTMLDivElement>(null)
  const count = state.messages.length
  const newest = state.messages.at(-1)
  const announcement =
    busy || newest === undefined
      ? ''
      : newest.role === 'agent'
        ? '研判回答已到达'
        : newest.role === 'notice' || newest.role === 'user'
          ? ''
          : '本地结果已更新'
  // The messages' chunk follows the panel once it is on screen, ready before the first answer.
  useEffect(() => {
    void loadMessages()
  }, [])
  // Keep the newest message and the turn under way in view.
  useEffect(() => {
    if (count > 0 || busy) end.current?.scrollIntoView({ block: 'end' })
  }, [count, busy])

  const onKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>): void => {
    // Enter confirming an input method's candidate belongs to the input method.
    if (event.key !== 'Enter' || event.shiftKey || event.nativeEvent.isComposing) return
    event.preventDefault()
    conversation.send()
  }
  const suggesting = /^\/\S*$/.test(state.draft) && !COMMANDS.some((item) => item.command.trim() === state.draft)

  return (
    <div className="flex min-h-0 flex-1 flex-col gap-3">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <SessionIdChip sessionId={state.sessionId} confirmed={state.sessionConfirmed} />
        <span className="flex items-center gap-1.5 text-xs text-text-3">
          <label htmlFor={symbolId}>交易对</label>
          <select
            id={symbolId}
            value={state.symbol}
            disabled={count > 0 || busy}
            title={count > 0 ? '会话已有消息，交易对不能更换；开始新对话后可选' : undefined}
            onChange={(event) => {
              conversation.setSymbol(event.target.value)
            }}
            className="h-7 rounded-control border border-rule-strong bg-ink-1 px-1.5 text-xs text-text-1 disabled:opacity-60"
          >
            {[...new Set([state.symbol, ...SYMBOLS])].map((symbol) => (
              <option key={symbol} value={symbol}>
                {symbol}
              </option>
            ))}
          </select>
        </span>
        <span className="ml-auto flex items-center gap-1">
          {onOpenPage !== undefined && (
            <Button size="sm" variant="ghost" onClick={onOpenPage}>
              <ArrowSquareOutIcon size={14} aria-hidden="true" />
              在研判页打开
            </Button>
          )}
          <Button
            size="sm"
            variant="ghost"
            disabled={busy || (count === 0 && state.history === 'idle')}
            title={busy ? '研判进行中，结束或停止后才能开始新对话' : undefined}
            onClick={conversation.restart}
          >
            新对话
          </Button>
        </span>
      </div>
      {state.context !== undefined && <ContextBanner context={state.context} />}
      {state.pending !== undefined && (
        <section
          aria-label="待确认的研判主题"
          className="flex flex-col gap-2 rounded-control border border-brand/40 bg-brand/8 px-3 py-2 text-sm"
        >
          <output>
            新的研判主题：{state.pending.label}（{state.pending.symbol}）。当前对话保持不变。
          </output>
          <div className="flex gap-2">
            <Button size="sm" variant="primary" disabled={busy} onClick={conversation.acceptPending}>
              新建并使用
            </Button>
            <Button size="sm" variant="ghost" onClick={conversation.dismissPending}>
              忽略
            </Button>
          </div>
          {busy && <p className="text-xs text-text-3">当前研判结束或停止后才能切换。</p>}
        </section>
      )}
      {/* Announced: an answer's or a local result's arrival, never the whole answer or the ticking wait
          (a running turn's stage and each notice are status lines of their own). */}
      <output className="sr-only">{announcement}</output>
      <div className="flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto pr-1">
        {state.history === 'loading' && (
          <div aria-busy="true" className="flex flex-col gap-3">
            <output className="text-sm text-text-3">正在读取历史消息…</output>
            <div aria-hidden="true" className="h-10 w-2/3 animate-pulse self-end rounded-control bg-ink-2" />
            <div aria-hidden="true" className="h-24 animate-pulse rounded-control bg-ink-2" />
          </div>
        )}
        {state.history === 'failed' && (
          <Notice tone="warning" icon={<WarningIcon size={16} />} title="历史消息读取失败">
            <span className="flex flex-col items-start gap-2">
              当前内容不能视为空会话；重新读取前不能继续发送，草稿会保留。
              <span className="flex gap-2">
                <Button size="sm" onClick={conversation.review}>
                  重新读取
                </Button>
                <Button size="sm" variant="ghost" onClick={conversation.restart}>
                  开始新对话
                </Button>
              </span>
            </span>
          </Notice>
        )}
        {count === 0 && !busy && state.history === 'idle' && (
          <Welcome
            onPick={(text) => {
              conversation.setDraft(text)
              document.getElementById(composerId)?.focus()
            }}
          />
        )}
        {(count > 0 || busy) && (
          <Suspense fallback={<p className="text-sm text-text-3">正在加载消息…</p>}>
            <MessageList
              conversation={conversation}
              messages={state.messages}
              running={state.running}
              symbol={state.symbol}
              feedback={state.feedback}
            />
          </Suspense>
        )}
        <div ref={end} />
      </div>
      <form
        className="flex flex-col gap-2"
        onSubmit={(event) => {
          event.preventDefault()
          conversation.send()
        }}
      >
        {suggesting && (
          <ul aria-label="本地命令" className="flex flex-col gap-1 rounded-control border border-rule p-2">
            {COMMANDS.map((item) => (
              <li key={item.command}>
                <button
                  type="button"
                  onClick={() => {
                    conversation.setDraft(item.command)
                    document.getElementById(composerId)?.focus()
                  }}
                  className="flex w-full flex-wrap items-baseline gap-x-2 rounded-control px-2 py-1 text-left hover:bg-ink-2"
                >
                  <span className="font-mono text-sm text-text-1">{item.command.trim()}</span>
                  <span className="text-xs text-text-2">{item.detail}</span>
                </button>
              </li>
            ))}
          </ul>
        )}
        <label className="sr-only" htmlFor={composerId}>
          研判问题
        </label>
        <textarea
          id={composerId}
          rows={3}
          value={state.draft}
          onChange={(event) => {
            conversation.setDraft(event.target.value)
          }}
          onKeyDown={onKeyDown}
          placeholder="输入问题，Enter 发送，Shift+Enter 换行；输入 / 查看本地命令"
          className="w-full resize-none rounded-control border border-rule-strong bg-ink-1 px-3 py-2 text-sm text-text-1 placeholder:text-text-3 focus:border-brand focus:outline-none"
        />
        <div className="flex items-center gap-2">
          {blocker !== undefined && !busy && <span className="text-xs text-text-3">{blocker}</span>}
          {busy ? (
            <Button size="sm" className="ml-auto" onClick={conversation.stop}>
              停止接收
            </Button>
          ) : (
            <Button
              size="sm"
              variant="primary"
              type="submit"
              className="ml-auto"
              disabled={state.draft.trim() === '' || blocker !== undefined}
            >
              {state.history === 'loading' ? '读取历史中' : '发送'}
            </Button>
          )}
        </div>
      </form>
    </div>
  )
}
