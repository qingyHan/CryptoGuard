import { ANSWER_FEEDBACK_TEXT, toolText, type AgentReply, type AnswerFeedback } from '@/domains/cognition'
import { Markdown, ScrollArea, Tag } from '@/shared/ui'

import { AnswerView } from './AnswerView'

const timeOf = (at: number): string => new Date(at).toLocaleTimeString('zh-CN', { hour12: false })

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

const FEEDBACKS: readonly AnswerFeedback[] = ['HELPFUL', 'MISLEADING', 'ADOPTED', 'IGNORED']

function Steps({ reply, live }: { reply: AgentReply; live: boolean }): React.JSX.Element {
  const tools = reply.steps.filter((step) => step.action !== undefined && step.action !== 'final_answer')
  return (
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
            {step.input !== undefined && <span className="font-mono break-all text-text-3">输入 {step.input}</span>}
            {step.observation !== undefined && (
              <ScrollArea
                preformatted
                label="工具返回"
                className="max-h-40 overflow-auto rounded-control bg-ink-2 p-2 whitespace-pre-wrap"
              >
                {step.observation}
              </ScrollArea>
            )}
          </li>
        ))}
      </ol>
      {live && reply.steps.every((step) => step.observation === undefined) && (
        <p className="mt-1 text-text-3">实时回答不含工具的输入与返回记录；重新打开会话后可查看完整步骤。</p>
      )}
    </details>
  )
}

export interface AgentMessageProps {
  reply: AgentReply
  at: number
  /** Arrived in this visit: its steps lack inputs and outputs. */
  live: boolean
  /** The pair the conversation is about. */
  symbol: string
  feedback: AnswerFeedback | undefined
  onFeedback: (feedback: AnswerFeedback) => void
}

/** A server answer: evidence standing, the answer, its view, its steps, its ids and the reader's verdict. */
export function AgentMessage({ reply, at, live, symbol, feedback, onFeedback }: AgentMessageProps): React.JSX.Element {
  const evidence = evidenceLine(reply)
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
      {reply.view !== undefined && !reply.truncated && <AnswerView view={reply.view} symbol={symbol} />}
      {reply.steps.length > 0 && <Steps reply={reply} live={live} />}
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        {reply.correlationId !== undefined && (
          <span className="text-xs break-all text-text-3">关联 ID {reply.correlationId}</span>
        )}
        <fieldset aria-label="这条回答对你" className="m-0 ml-auto flex gap-1 border-0 p-0">
          {FEEDBACKS.map((value) => (
            <button
              key={value}
              type="button"
              aria-pressed={feedback === value}
              onClick={() => {
                onFeedback(value)
              }}
              className="rounded-control px-2 py-1 text-xs text-text-2 transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1 aria-pressed:bg-accent aria-pressed:font-medium aria-pressed:text-on-accent"
            >
              {ANSWER_FEEDBACK_TEXT[value]}
            </button>
          ))}
        </fieldset>
      </div>
    </article>
  )
}
