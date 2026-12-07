import type { UseQueryResult } from '@tanstack/react-query'
import type { ReactNode } from 'react'

import { useRefusal } from '@/shared/lib/errors'
import { useNow } from '@/shared/lib/clock'
import { formatAge } from '@/shared/lib/format'
import { Button } from '../button'
import { FreshnessStamp } from '../freshness'
import { Panel } from '../panel'
import { ErrorState } from '../state'

export interface ReadPanelProps<T> {
  id: string
  title: string
  question?: string
  primary?: boolean
  read: UseQueryResult<T>
  /** Keep prior data visible after a failed refresh and mark it stale. */
  shouldKeepStaleData?: boolean
  /** What the panel reads, in words, for its failure message: 「风控决策」. */
  subject: string
  children: (data: T) => ReactNode
}

/**
 * A panel of one read: it loads, fails and is retried on its own. Earlier data can stay visible
 * with its age after a failed refresh. After refusal the data stays hidden until a read succeeds.
 */
export function ReadPanel<T>({
  id,
  title,
  question,
  primary,
  read,
  shouldKeepStaleData = true,
  subject,
  children,
}: ReadPanelProps<T>): React.JSX.Element {
  const now = useNow()
  // A refusal outlasts later failures of other kinds: what was read before it stays hidden until a
  // read succeeds again.
  const denied = useRefusal(read)
  const data = denied || (read.isError && !shouldKeepStaleData) ? undefined : read.data
  const retry = (): void => {
    void read.refetch()
  }
  const stamp =
    data === undefined || read.dataUpdatedAt === 0 ? undefined : (
      <FreshnessStamp freshness={read.isError ? 'stale' : 'fresh'} age={formatAge(read.dataUpdatedAt, now)} />
    )
  return (
    <div id={id} className="scroll-mt-24">
      <Panel
        title={title}
        {...(question === undefined ? {} : { question })}
        {...(primary === undefined ? {} : { primary })}
        {...(stamp === undefined ? {} : { tools: stamp })}
      >
        {denied ? (
          <p className="text-sm text-text-2">当前账号无权查看{subject}。</p>
        ) : data === undefined ? (
          read.isError ? (
            <ErrorState title={`${subject}读取失败`} onRetry={retry} retrying={read.isFetching}>
              其余面板不受影响。
            </ErrorState>
          ) : (
            <div aria-busy="true" className="flex flex-col gap-2">
              <span className="sr-only">正在读取{subject}</span>
              <div aria-hidden="true" className="h-4 w-1/2 animate-pulse rounded-control bg-ink-2" />
              <div aria-hidden="true" className="h-20 animate-pulse rounded-control bg-ink-2" />
            </div>
          )
        ) : (
          <>
            {read.isError && (
              <p className="flex flex-wrap items-center gap-2 text-xs text-warning-fg">
                最近一次刷新失败，显示的是 {formatAge(read.dataUpdatedAt, now)}读到的{subject}。
                <Button size="sm" variant="ghost" disabled={read.isFetching} onClick={retry}>
                  重试
                </Button>
              </p>
            )}
            {children(data)}
          </>
        )}
      </Panel>
    </div>
  )
}
