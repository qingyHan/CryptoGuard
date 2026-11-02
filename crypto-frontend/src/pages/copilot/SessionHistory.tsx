import { TrashIcon } from '@phosphor-icons/react/dist/csr/Trash'
import { useQuery } from '@tanstack/react-query'
import { useState, useSyncExternalStore } from 'react'

import { cognitionQueries, type ChatSession } from '@/domains/cognition'
import { ApiError, failureText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, ConfirmDialog, IconButton } from '@/shared/ui'

import type { Conversation } from './conversation'

const DEFAULT_TITLE = 'BTC-USDT'

const titleOf = (session: ChatSession): string => session.title ?? session.symbol ?? DEFAULT_TITLE

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

/** Why the list could not be read: the cognition service down is said as such, not as an empty list. */
const unavailableText = (error: unknown): string =>
  error instanceof ApiError && error.kind === 'server'
    ? '认知服务暂不可用'
    : `历史会话读取失败（${failureText(error)}）`

export interface SessionHistoryProps {
  platform: Platform
  conversation: Conversation
  /** Called after a conversation was opened from the list (the narrow layout closes its drawer). */
  onOpened?: () => void
}

/** The reader's saved conversations: open one, start a new one, delete one. Locked while a turn runs. */
export function SessionHistory({ platform, conversation, onOpened }: SessionHistoryProps): React.JSX.Element {
  const state = useSyncExternalStore(conversation.subscribe, conversation.snapshot)
  const sessions = useQuery(cognitionQueries.sessions(platform))
  const [asked, setAsked] = useState<ChatSession | undefined>(undefined)
  const busy = state.running !== undefined
  const lock = busy ? '研判进行中，结束或停止后才能切换、新建或删除会话' : undefined

  return (
    <nav aria-label="历史会话" className="flex min-h-0 flex-col gap-3">
      <Button
        variant="primary"
        size="sm"
        disabled={busy}
        title={lock}
        onClick={() => {
          conversation.restart()
          onOpened?.()
        }}
      >
        开始新对话
      </Button>
      {lock !== undefined && <p className="text-xs text-text-3">{lock}</p>}
      {state.sessionNotice !== undefined && (
        <output
          className={state.sessionNotice.tone === 'positive' ? 'text-xs text-consensus-fg' : 'text-xs text-warning-fg'}
        >
          {state.sessionNotice.text}
        </output>
      )}
      {sessions.isPending && (
        <ul aria-busy="true" aria-label="正在读取历史会话" className="flex flex-col gap-2">
          {[0, 1, 2].map((row) => (
            <li key={row} className="h-12 animate-pulse rounded-control bg-ink-2" />
          ))}
        </ul>
      )}
      {sessions.isError && (
        <div className="flex flex-col items-start gap-2 text-sm text-text-2">
          <p>{unavailableText(sessions.error)}</p>
          <Button
            size="sm"
            disabled={sessions.isFetching}
            onClick={() => {
              void sessions.refetch()
            }}
          >
            {sessions.isFetching ? '正在重新读取' : '重新读取'}
          </Button>
        </div>
      )}
      {sessions.isSuccess && sessions.data.length === 0 && <p className="text-sm text-text-3">暂无历史会话</p>}
      {sessions.isSuccess && sessions.data.length > 0 && (
        <ul className="flex min-h-0 flex-col gap-1 overflow-y-auto">
          {sessions.data.map((session) => {
            const current = session.sessionId === state.sessionId
            const deleting = state.deleting.includes(session.sessionId)
            const title = titleOf(session)
            return (
              <li key={session.sessionId} className="group flex items-stretch gap-1">
                <button
                  type="button"
                  aria-current={current ? 'true' : undefined}
                  disabled={busy || deleting}
                  title={deleting ? '该会话正在删除' : lock}
                  onClick={() => {
                    conversation.open(session)
                    onOpened?.()
                  }}
                  className="flex min-w-0 flex-1 flex-col gap-0.5 rounded-control px-2 py-1.5 text-left transition-colors duration-150 ease-out hover:bg-ink-2 disabled:cursor-not-allowed disabled:opacity-60 aria-[current=true]:bg-brand/10"
                >
                  <span className="truncate text-sm text-text-1">{title}</span>
                  <span className="flex gap-2 text-xs text-text-3 tabular">
                    <span>{session.symbol ?? DEFAULT_TITLE}</span>
                    {session.messageCount !== undefined && session.messageCount > 0 && (
                      <span>{session.messageCount} 条</span>
                    )}
                    <span>{session.updatedAt === undefined ? '—' : TIME.format(session.updatedAt)}</span>
                    {deleting && <span>删除中…</span>}
                  </span>
                </button>
                <IconButton
                  label={`删除会话 ${title}`}
                  disabled={busy || deleting}
                  onClick={() => {
                    setAsked(session)
                  }}
                >
                  <TrashIcon size={16} aria-hidden="true" />
                </IconButton>
              </li>
            )
          })}
        </ul>
      )}
      <ConfirmDialog
        open={asked !== undefined}
        onOpenChange={(open) => {
          if (!open) setAsked(undefined)
        }}
        title="删除会话"
        description={`删除「${asked === undefined ? '' : titleOf(asked)}」及其全部消息与推理记录，不可恢复。`}
        confirmLabel="删除"
        onConfirm={() => {
          if (asked !== undefined) void conversation.remove(asked.sessionId)
          setAsked(undefined)
        }}
      />
    </nav>
  )
}
