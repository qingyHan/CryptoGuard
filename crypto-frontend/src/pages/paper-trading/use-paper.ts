import { useMutation, useQuery, useQueryClient, type UseQueryResult } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'

import { cognitionMutations } from '@/domains/cognition'
import {
  advanced,
  executionMutations,
  executionQueries,
  paperSignalEvent,
  type BarSignal,
  type PaperDraft,
  type PaperSnapshot,
} from '@/domains/execution'
import { ApiError, refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { feedFeedback } from './feed-feedback'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

interface FeedOutcome {
  accountId: string
  tone: 'brand' | 'neutral' | 'warning'
  text: string
}

export interface Paper {
  read: UseQueryResult<PaperSnapshot>
  /** A start, a feed, a stop or a delete is under way; the others wait for it. */
  busy: boolean
  /** What the last feed did, for the account it was made for. */
  outcome: FeedOutcome | undefined
  start: (draft: PaperDraft) => Promise<PaperSnapshot | undefined>
  startFailure: string | undefined
  feedRealtime: () => void
  feedDebug: (bar: { open: number; close: number; signal: BarSignal }) => void
  /** Makes the account read-only; says so, or why not. */
  stop: () => void
  /** Deletes the account; true once the backend confirmed it. */
  remove: () => Promise<boolean>
}

/**
 * One paper account and what can be done to it. Writes never overlap. A feed's answer is applied only
 * to the account it was made for and only while the page is open; it says whether the account moved
 * on (the backend says whether it took the bar, and why not), and the usage event is sent only when it did.
 */
export function usePaper(platform: Platform, accountId: string | undefined): Paper {
  const client = useQueryClient()
  const read = useQuery({ ...executionQueries.paper(platform, accountId ?? ''), enabled: accountId !== undefined })
  const startMutation = useMutation(executionMutations.startPaper(platform))
  const feedMutation = useMutation(executionMutations.feed(platform))
  const stopMutation = useMutation(executionMutations.stopPaper(platform))
  const deleteMutation = useMutation(executionMutations.deletePaper(platform))
  const kpi = useMutation(cognitionMutations.kpiEvent(platform))
  const [outcome, setOutcome] = useState<FeedOutcome | undefined>(undefined)
  // Ends the page's requests when it is left: a resource to release, made in the effect so StrictMode's
  // second mount gets a live one.
  const open = useRef<AbortController | undefined>(undefined)
  useEffect(() => {
    const controller = new AbortController()
    open.current = controller
    return () => {
      controller.abort()
    }
  }, [])
  // The account shown now, for answers that land after the reader switched to another one.
  const shown = useRef(accountId)
  useEffect(() => {
    shown.current = accountId
  }, [accountId])

  const busy = startMutation.isPending || feedMutation.isPending || stopMutation.isPending || deleteMutation.isPending
  const listChanged = (): void => {
    void client.invalidateQueries({ queryKey: executionQueries.paperAccountsKey() })
  }

  const feed = async (
    kind: 'realtime' | 'debug',
    bar?: { open: number; close: number; signal: BarSignal },
  ): Promise<void> => {
    const signal = open.current?.signal
    const before = read.data
    if (signal === undefined || accountId === undefined || before === undefined || busy) return
    const interval = before.interval ?? '1m'
    const at = Date.now()
    // A periodic read already out could answer after the feed and put the account back as it was.
    await client.cancelQueries({ queryKey: executionQueries.paperKey(accountId) })
    try {
      const after = await feedMutation.mutateAsync(
        kind === 'realtime' || bar === undefined
          ? { kind: 'realtime', accountId, interval, signal }
          : { kind: 'debug', accountId, interval, bar, at, signal },
      )
      if (signal.aborted || shown.current !== accountId) return
      client.setQueryData(executionQueries.paperKey(accountId), after)
      const progress = kind === 'realtime' ? after.feedProgress : undefined
      if (progress !== undefined) {
        const feedback = feedFeedback(progress)
        setOutcome({ accountId, tone: feedback.tone, text: feedback.text })
        if (!advanced(after) || progress.status !== 'current' || progress.recovered !== 0) return
      }
      if (!advanced(after)) {
        setOutcome({
          accountId,
          tone: 'neutral',
          text:
            after.rejectReason === 'stale'
              ? '这根 Bar 早于账户的最新一根，后端没有采纳，账户没有变化。'
              : '没有新 Bar：后端已有同一时刻的 Bar，账户没有变化。',
        })
        return
      }
      if (progress === undefined)
        setOutcome({
          accountId,
          tone: 'brand',
          text: `已推进到 ${after.lastBarAt === undefined ? '—' : TIME.format(after.lastBarAt)} 的 Bar。`,
        })
      const event = paperSignalEvent(
        after,
        kind === 'realtime' || bar === undefined
          ? {
              signal: undefined,
              signalSource: 'SYSTEM',
              dataSource: undefined,
              feedMode: 'REALTIME',
              interval,
              at: undefined,
            }
          : {
              signal: bar.signal,
              signalSource: 'MANUAL',
              dataSource: 'MANUAL',
              feedMode: 'MANUAL_DEBUG',
              interval,
              at,
            },
        Date.now() - at,
      )
      kpi.mutate({ eventType: 'paper_trading_signal', alertId: undefined, clientTs: Date.now(), ...event })
    } catch (error) {
      if (signal.aborted || shown.current !== accountId) return
      // 409: the account was stopped elsewhere; read it again so the page shows it read-only.
      if (error instanceof ApiError && error.status === 409) {
        void client.invalidateQueries({ queryKey: executionQueries.paperKey(accountId) })
      }
      setOutcome({
        accountId,
        tone: 'warning',
        text: `${kind === 'realtime' ? '拉取实时 Bar' : '写入调试 Bar'}失败：${refusalText(error)}。账户保持原样。`,
      })
    }
  }

  const start = async (draft: PaperDraft): Promise<PaperSnapshot | undefined> => {
    if (busy) return undefined
    try {
      const snapshot = await startMutation.mutateAsync(draft)
      client.setQueryData(executionQueries.paperKey(snapshot.accountId), snapshot)
      listChanged()
      return snapshot
    } catch {
      return undefined
    }
  }

  const stop = async (): Promise<void> => {
    if (busy || accountId === undefined) return
    await client.cancelQueries({ queryKey: executionQueries.paperKey(accountId) })
    try {
      const after = await stopMutation.mutateAsync(accountId)
      listChanged()
      if (open.current?.signal.aborted === true || shown.current !== accountId) return
      client.setQueryData(executionQueries.paperKey(accountId), after)
      setOutcome({ accountId, tone: 'neutral', text: '账户已停止：只读，不再接受喂数，后端也不再自动推进。' })
    } catch (error) {
      if (open.current?.signal.aborted === true || shown.current !== accountId) return
      setOutcome({ accountId, tone: 'warning', text: `停止失败：${refusalText(error)}。账户保持原样。` })
    }
  }

  const remove = async (): Promise<boolean> => {
    if (busy || accountId === undefined) return false
    try {
      await deleteMutation.mutateAsync(accountId)
      client.removeQueries({ queryKey: executionQueries.paperKey(accountId) })
      listChanged()
      return true
    } catch (error) {
      if (open.current?.signal.aborted === true || shown.current !== accountId) return false
      setOutcome({ accountId, tone: 'warning', text: `删除失败：${refusalText(error)}。账户保持原样。` })
      return false
    }
  }

  return {
    read,
    busy,
    outcome: outcome?.accountId === accountId ? outcome : undefined,
    start,
    startFailure: startMutation.isError ? refusalText(startMutation.error) : undefined,
    feedRealtime: () => {
      void feed('realtime')
    },
    feedDebug: (bar) => {
      void feed('debug', bar)
    },
    stop: () => {
      void stop()
    },
    remove,
  }
}
