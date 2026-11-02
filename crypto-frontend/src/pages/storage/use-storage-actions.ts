import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState, type RefObject } from 'react'

import {
  isFinished,
  JOB_POLL_LIMIT_MS,
  storageMutations,
  storageQueries,
  type LifecycleJob,
  type PolicyDraft,
} from '@/domains/storage'
import { isAccessDenied, refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

type Outcome<T> = { ok: true; value: T } | { ok: false; reason: string | undefined }

export interface StorageActions {
  /** A write is under way: the others wait. */
  busy: boolean
  /** The run last started here, as the backend last reported it. */
  job: LifecycleJob | undefined
  /** The run is still under way and being asked about. */
  following: boolean
  /** The run was followed for the longest the page waits and is still not over. */
  gaveUp: boolean
  /** Asking about the run was refused: it is no longer followed. */
  refused: boolean
  run: (dryRun: boolean) => Promise<Outcome<LifecycleJob>>
  savePolicy: (policyId: number, draft: PolicyDraft) => Promise<Outcome<undefined>>
}

const reasonOf = (action: string, error: unknown): string =>
  isAccessDenied(error) ? `${action}失败：当前账号无权执行此操作` : `${action}失败：${refusalText(error)}`

interface Started {
  job: LifecycleJob
  at: number
}

/**
 * Clean-up runs and policy changes, one at a time; none while the page is refused. A run the backend
 * reports as still under way is asked about every few seconds until it is over, for at most ten
 * minutes, and not while the page is refused; once asking about it is refused, it is no longer asked. A write started before a refusal is not trusted. After
 * every write, and when a followed run is over, the page is read again.
 */
export function useStorageActions(
  platform: Platform,
  denied: boolean,
  deniedAt: RefObject<number | undefined>,
): StorageActions {
  const client = useQueryClient()
  const runMutation = useMutation(storageMutations.runJob(platform))
  const saveMutation = useMutation(storageMutations.updatePolicy(platform))
  const [started, setStarted] = useState<Started | undefined>(undefined)
  // The run that is over, that the page stopped waiting for, or that it may not ask about: it is no
  // longer asked about.
  const [settled, setSettled] = useState<{ jobId: string; end: 'over' | 'gave-up' | 'refused' } | undefined>(undefined)
  const lock = useRef(false)

  const jobId = started?.job.jobId ?? ''
  const waiting = started !== undefined && !isFinished(started.job) && settled?.jobId !== jobId
  const followed = useQuery({ ...storageQueries.job(platform, jobId, true), enabled: waiting && !denied })
  const job = started === undefined ? undefined : (followed.data ?? started.job)
  if (waiting && job !== undefined) {
    const askedAt = Math.max(followed.dataUpdatedAt, followed.errorUpdatedAt)
    if (isFinished(job)) setSettled({ jobId, end: 'over' })
    else if (followed.isError && isAccessDenied(followed.error)) setSettled({ jobId, end: 'refused' })
    else if (askedAt - started.at > JOB_POLL_LIMIT_MS) setSettled({ jobId, end: 'gave-up' })
  }

  // A followed run that is over changed what the page shows, and a refused one may mean the page is
  // refused too: read it again.
  useEffect(() => {
    if (settled !== undefined && settled.end !== 'gave-up')
      void client.invalidateQueries({ queryKey: storageQueries.all() })
  }, [client, settled])

  const write = async <T>(action: string, apply: () => Promise<T>): Promise<Outcome<T>> => {
    if (lock.current || denied) return { ok: false, reason: undefined }
    lock.current = true
    const startedAt = Date.now()
    const refusedSince = (): boolean => deniedAt.current !== undefined && deniedAt.current >= startedAt
    try {
      const value = await apply()
      if (refusedSince()) return { ok: false, reason: undefined }
      void client.invalidateQueries({ queryKey: storageQueries.all() })
      return { ok: true, value }
    } catch (error) {
      return { ok: false, reason: refusedSince() ? undefined : reasonOf(action, error) }
    } finally {
      lock.current = false
    }
  }

  return {
    busy: runMutation.isPending || saveMutation.isPending,
    job,
    following: waiting && !denied,
    gaveUp: settled?.jobId === jobId && settled.end === 'gave-up',
    refused: settled?.jobId === jobId && settled.end === 'refused',
    run: async (dryRun) => {
      const outcome = await write(dryRun ? '演练' : '清理', () => runMutation.mutateAsync(dryRun))
      if (outcome.ok) {
        // The answer is the run as it stands; one still under way is asked about from now on.
        client.setQueryData(storageQueries.job(platform, outcome.value.jobId ?? '', false).queryKey, outcome.value)
        setStarted({ job: outcome.value, at: Date.now() })
      }
      return outcome
    },
    savePolicy: async (policyId, draft) => {
      const outcome = await write('保存策略', () => saveMutation.mutateAsync({ policyId, draft }))
      return outcome.ok ? { ok: true, value: undefined } : outcome
    },
  }
}
