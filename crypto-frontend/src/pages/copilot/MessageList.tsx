import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { CircleNotchIcon } from '@phosphor-icons/react/dist/csr/CircleNotch'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { XCircleIcon } from '@phosphor-icons/react/dist/csr/XCircle'

import { toolText, type ToolRun } from '@/domains/cognition'
import { useNow } from '@/shared/lib/clock'
import { Button, Markdown, Notice } from '@/shared/ui'

import { AgentMessage } from './AgentMessage'
import type { Conversation, Message, Running } from './conversation'
import { LocalResult } from './LocalResult'

/**
 * The conversation's messages and the turn under way: a chunk of its own (Markdown, the charts), loaded
 * once there is something to show, so an empty conversation opens without it.
 */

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

const LOCAL_STAGE = { rule: '正在编译规则并在近期 K 线上试算…', replay: '正在进行反事实回放…' } as const

/** The turn under way, driven by the server's events; the clock only counts the wait. */
function RunningCard({ running }: { running: Running }): React.JSX.Element {
  const now = useNow()
  const { progress } = running
  const seconds = Math.max(0, Math.floor((now - running.startedAt) / 1000))
  const stage =
    running.kind !== 'turn'
      ? LOCAL_STAGE[running.kind]
      : progress.concluding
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

function MessageItem({
  message,
  conversation,
  symbol,
  feedback,
  running,
}: {
  message: Message
  conversation: Conversation
  symbol: string
  feedback: ReturnType<Conversation['snapshot']>['feedback']
  running: boolean
}): React.JSX.Element {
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
      // A status line of its own: read out once, where it stands.
      <output className="block">
        <Notice tone={message.tone === 'warning' ? 'warning' : 'neutral'} icon={<WarningIcon size={16} />}>
          <span className="flex flex-col items-start gap-2">
            {message.text}
            {message.review && (
              <Button size="sm" variant="ghost" disabled={running} onClick={conversation.review}>
                打开会话核对结果
              </Button>
            )}
          </span>
        </Notice>
      </output>
    )
  }
  if (message.role === 'agent') {
    return (
      <AgentMessage
        reply={message.reply}
        at={message.at}
        live={message.live}
        symbol={symbol}
        feedback={feedback[message.id]}
        onFeedback={(value) => {
          conversation.rate(message.id, value)
        }}
      />
    )
  }
  const unanswered =
    message.failure === undefined && (message.role === 'rule' ? message.trial : message.replay) === undefined
  return <LocalResult message={message} running={running && unanswered} />
}

export interface MessageListProps {
  conversation: Conversation
  messages: readonly Message[]
  running: Running | undefined
  symbol: string
  feedback: ReturnType<Conversation['snapshot']>['feedback']
}

export function MessageList({
  conversation,
  messages,
  running,
  symbol,
  feedback,
}: MessageListProps): React.JSX.Element {
  return (
    <>
      {messages.map((message) => (
        <MessageItem
          key={message.id}
          message={message}
          conversation={conversation}
          symbol={symbol}
          feedback={feedback}
          running={running !== undefined}
        />
      ))}
      {running !== undefined && <RunningCard running={running} />}
    </>
  )
}
