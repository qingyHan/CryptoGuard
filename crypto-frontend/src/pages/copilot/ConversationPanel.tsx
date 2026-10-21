import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { CircleNotchIcon } from '@phosphor-icons/react/dist/csr/CircleNotch'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { XCircleIcon } from '@phosphor-icons/react/dist/csr/XCircle'
import { useEffect, useRef, useSyncExternalStore, type KeyboardEvent } from 'react'

import { toolText, type AgentReply, type CopilotLaunch, type ToolRun } from '@/domains/cognition'
import { useNow } from '@/shared/lib/clock'
import { Button, Markdown, Notice, Tag } from '@/shared/ui'

import type { Conversation, Message, Running } from './conversation'

const timeOf = (at: number): string => new Date(at).toLocaleTimeString('zh-CN', { hour12: false })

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

const TOOL_STATE: Readonly<Record<ToolRun['status'], string>> = {
  running: '执行中',
  returned: '已返回',
  failed: '执行失败',
}

/** One tool call of the running turn, and what it became. */
function ToolLine({ run }: { run: ToolRun }): React.JSX.Element {
  const icon =
    run.status === 'running' ? (
      <CircleNotchIcon size={14} className="animate-spin motion-reduce:animate-none" aria-hidden="true" />
    ) : run.status === 'failed' ? (
      <XCircleIcon size={14} className="text-critical-fg" aria-hidden="true" />
    ) : (
      <CheckCircleIcon
        size={14}
        className={run.evidence === undefined ? 'text-text-3' : 'text-consensus-fg'}
        aria-hidden="true"
      />
    )
  const outcome =
    run.status === 'returned'
      ? run.evidence === undefined
        ? '已返回，未形成证据'
        : '已形成证据'
      : TOOL_STATE[run.status]
  return (
    <li className="flex flex-wrap items-center gap-x-2 gap-y-0.5 text-xs">
      {icon}
      <span className="text-text-1">{toolText(run.tool)}</span>
      <span className="text-text-3">{outcome}</span>
      {run.evidence !== undefined && (
        <span className="text-text-3">
          {run.evidence.provenance}
          {run.evidence.source !== undefined && ` · ${run.evidence.source}`}
        </span>
      )}
    </li>
  )
}

/** The turn under way, driven by the server's events; the clock only counts the wait. */
function RunningCard({ running }: { running: Running }): React.JSX.Element {
  const now = useNow()
  const { progress } = running
  const seconds = Math.max(0, Math.floor((now - running.startedAt) / 1000))
  const stage = progress.concluding
    ? '结论已生成，正在确认保存…'
    : progress.round !== undefined
      ? `第 ${String(progress.round + 1)} 轮推理与取证`
      : progress.accepted
        ? '请求已接收，等待服务端处理…'
        : '正在连接研判服务…'
  return (
    <section
      aria-label="研判进度"
      aria-busy="true"
      className="flex flex-col gap-2 rounded-control border border-rule p-3"
    >
      <p className="flex items-center gap-2 text-sm text-text-1">
        <CircleNotchIcon size={16} className="animate-spin motion-reduce:animate-none" aria-hidden="true" />
        <output>{stage}</output>
        <span className="ml-auto text-xs text-text-3 tabular">已等待 {seconds} 秒</span>
      </p>
      {progress.tools.length > 0 && (
        <ol aria-label="实时证据清单" className="flex flex-col gap-1">
          {progress.tools.map((run) => (
            <ToolLine key={run.id} run={run} />
          ))}
        </ol>
      )}
      {progress.answer !== '' && <Markdown>{progress.answer}</Markdown>}
    </section>
  )
}

/** Whether the answer rests on project evidence, as the server says it; unknown stays unknown. */
function evidenceLine(reply: AgentReply): { tone: 'ok' | 'warning' | 'neutral'; text: string } {
  if (reply.grounded === true) {
    return {
      tone: 'ok',
      text: reply.evidenceCount === undefined ? '项目证据（数量未知）' : `项目证据 ${String(reply.evidenceCount)} 项`,
    }
  }
  if (reply.grounded === false) return { tone: 'warning', text: '项目证据不足' }
  return { tone: 'neutral', text: '证据资格未知' }
}

function AgentMessage({ reply, at }: { reply: AgentReply; at: number }): React.JSX.Element {
  const evidence = evidenceLine(reply)
  const tools = reply.steps.filter((step) => step.action !== undefined && step.action !== 'final_answer')
  return (
    <article aria-label="研判回答" className="flex flex-col gap-2">
      <div className="flex flex-wrap items-center gap-2 text-xs text-text-3">
        <Tag tone={evidence.tone}>{evidence.text}</Tag>
        {reply.templateFallback === true && <span>降级：{reply.fallbackReason ?? '原因未提供'}</span>}
        {reply.dataMissingReason !== undefined && <span>缺失数据：{reply.dataMissingReason}</span>}
        <span className="ml-auto tabular">{timeOf(reply.createdAt ?? at)}</span>
      </div>
      <Markdown>{reply.answer}</Markdown>
      {reply.truncated && (
        <p className="text-xs text-text-3">
          本次流式结果未完整展示，部分步骤或图表已省略；这不表示没有证据，完整记录在会话历史中。
        </p>
      )}
      {reply.view !== undefined && !reply.truncated && (
        <details className="text-xs">
          <summary className="cursor-pointer text-text-2">附带数据：{reply.view.title ?? reply.view.type}</summary>
          <pre className="mt-1 max-h-64 overflow-auto rounded-control bg-ink-2 p-2">
            {JSON.stringify(reply.view.data, null, 2)}
          </pre>
        </details>
      )}
      {reply.steps.length > 0 && (
        <details className="text-xs">
          <summary className="cursor-pointer text-text-2">
            执行步骤 {reply.steps.length} 条 · 工具调用 {tools.length} 次
          </summary>
          <ol className="mt-1 flex flex-col gap-1.5">
            {reply.steps.map((step) => (
              <li key={step.position} className="flex flex-col gap-0.5">
                <span className="text-text-1">
                  步骤 {step.number} · {step.action === undefined ? '未记录动作' : toolText(step.action)}
                  {step.durationMs !== undefined && (
                    <span className="text-text-3 tabular"> · {Math.round(step.durationMs)} ms</span>
                  )}
                </span>
                {step.thought !== undefined && <span className="text-text-2">{step.thought}</span>}
                {step.observation !== undefined && (
                  <pre className="max-h-40 overflow-auto rounded-control bg-ink-2 p-2 whitespace-pre-wrap">
                    {step.observation}
                  </pre>
                )}
              </li>
            ))}
          </ol>
          {reply.steps.every((step) => step.observation === undefined) && (
            <p className="mt-1 text-text-3">实时回答不含工具的输入与返回记录；重新打开会话后可查看完整步骤。</p>
          )}
        </details>
      )}
      {reply.correlationId !== undefined && <p className="text-xs text-text-3">关联 ID：{reply.correlationId}</p>}
    </article>
  )
}

function MessageItem({ message }: { message: Message }): React.JSX.Element {
  if (message.role === 'user') {
    return (
      <div className="ml-8 self-end rounded-control bg-brand/10 px-3 py-2 text-sm whitespace-pre-wrap text-text-1">
        <span className="sr-only">我的问题：</span>
        {message.text}
      </div>
    )
  }
  if (message.role === 'notice') {
    return (
      <Notice tone={message.tone === 'warning' ? 'warning' : 'neutral'} icon={<WarningIcon size={16} />}>
        {message.text}
      </Notice>
    )
  }
  return <AgentMessage reply={message.reply} at={message.at} />
}

export interface ConversationPanelProps {
  conversation: Conversation
}

/** The investigation conversation: its subject, the messages, the turn under way and the composer. */
export function ConversationPanel({ conversation }: ConversationPanelProps): React.JSX.Element {
  const state = useSyncExternalStore(conversation.subscribe, conversation.snapshot)
  const busy = state.running !== undefined
  const end = useRef<HTMLDivElement>(null)
  const count = state.messages.length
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

  return (
    <div className="flex min-h-0 flex-1 flex-col gap-3">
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
      <div className="flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto pr-1" aria-live="polite">
        {count === 0 && !busy && (
          <p className="text-sm text-text-3">
            提出一个问题，研判会先查询项目内的行情、预警、套利与模型证据，再给出只读判断。问题不会自动发送。
          </p>
        )}
        {state.messages.map((message) => (
          <MessageItem key={message.id} message={message} />
        ))}
        {state.running !== undefined && <RunningCard running={state.running} />}
        <div ref={end} />
      </div>
      <form
        className="flex flex-col gap-2"
        onSubmit={(event) => {
          event.preventDefault()
          conversation.send()
        }}
      >
        <label className="sr-only" htmlFor="copilot-composer">
          研判问题
        </label>
        <textarea
          id="copilot-composer"
          rows={3}
          value={state.draft}
          onChange={(event) => {
            conversation.setDraft(event.target.value)
          }}
          onKeyDown={onKeyDown}
          placeholder="输入问题，Enter 发送，Shift+Enter 换行"
          className="w-full resize-none rounded-control border border-rule-strong bg-ink-1 px-3 py-2 text-sm text-text-1 placeholder:text-text-3 focus:border-brand focus:outline-none"
        />
        <div className="flex items-center gap-2">
          <Button size="sm" variant="ghost" disabled={busy || count === 0} onClick={conversation.restart}>
            新对话
          </Button>
          {busy && <span className="text-xs text-text-3">研判进行中，结束或停止后才能开始新对话</span>}
          {busy ? (
            <Button size="sm" className="ml-auto" onClick={conversation.stop}>
              停止接收
            </Button>
          ) : (
            <Button size="sm" variant="primary" type="submit" className="ml-auto" disabled={state.draft.trim() === ''}>
              发送
            </Button>
          )}
        </div>
      </form>
    </div>
  )
}
