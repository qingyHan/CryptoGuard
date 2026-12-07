import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useRef, useState, type RefObject } from 'react'

import {
  dqMutations,
  dqQueries,
  withAnswer,
  type AcknowledgeDraft,
  type DqControlPatch,
  type DqRead,
  type OverrideDraft,
  type ReleaseDraft,
} from '@/domains/dq'
import { ApiError, isAccessDenied, refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

/** What the last write did, said once where the operator is looking. */
interface ActionNotice {
  tone: 'ok' | 'warning'
  text: string
}

export interface DqActions {
  writeSequence: number | undefined
  notice: ActionNotice | undefined
  dismissNotice: () => void
  /** A write is under way: the others wait. */
  busy: boolean
  override: (draft: OverrideDraft) => Promise<boolean>
  release: (draft: ReleaseDraft) => Promise<boolean>
  acknowledge: (draft: AcknowledgeDraft) => Promise<boolean>
}

/**
 * The workbench's writes, one at a time, in the signed-in user's name. A write's answer is laid over the
 * control plane at once, the write ends, and everything is read again. If the page was refused while a write was under
 * way, its outcome is not trusted: nothing is changed and nothing is said. A write the backend refuses
 * for the account says so; it does not refuse the page, whose reads are a different permission.
 */
export function useDqActions(
  platform: Platform,
  operator: string | undefined,
  deniedAt: RefObject<number | undefined>,
): DqActions {
  const client = useQueryClient()
  const [notice, setNotice] = useState<ActionNotice | undefined>(undefined)
  const [writeSequence, setWriteSequence] = useState<number | undefined>(undefined)
  const override = useMutation(dqMutations.override(platform, setWriteSequence))
  const release = useMutation(dqMutations.release(platform, setWriteSequence))
  const acknowledge = useMutation(dqMutations.acknowledge(platform, setWriteSequence))
  // Two clicks in one frame both see `busy` false: the lock is taken before the first await.
  const lock = useRef(false)

  const run = async (action: string, write: () => Promise<DqControlPatch>, done: string): Promise<boolean> => {
    if (lock.current || operator === undefined) return false
    lock.current = true
    const startedAt = Date.now()
    const refusedSince = (): boolean => deniedAt.current !== undefined && deniedAt.current >= startedAt
    setNotice(undefined)
    try {
      const patch = await write()
      if (refusedSince()) return false
      client.setQueriesData<DqRead>({ queryKey: dqQueries.workbenches() }, (read) =>
        read === undefined ? read : withAnswer(read, patch),
      )
      setNotice({ tone: 'ok', text: done })
      // Read again without holding the write open: the answer is already on the page.
      return true
    } catch (error) {
      if (refusedSince()) return false
      const uncertain =
        error instanceof ApiError && ['server', 'network', 'timeout', 'aborted', 'contract'].includes(error.kind)
      setNotice({
        tone: 'warning',
        text: isAccessDenied(error)
          ? `${action}失败：当前账号无权执行此操作`
          : uncertain
            ? `${action}结果待核对：${refusalText(error)}；请求可能已生效，请刷新核对后再操作`
            : `${action}失败：${refusalText(error)}`,
      })
      return false
    } finally {
      lock.current = false
      if (!refusedSince()) {
        void client.invalidateQueries({ queryKey: dqQueries.workbenches() })
        void client.invalidateQueries({ queryKey: dqQueries.autonomyChecks() })
      }
    }
  }

  return {
    writeSequence,
    notice,
    dismissNotice: () => {
      setNotice(undefined)
    },
    busy: override.isPending || release.isPending || acknowledge.isPending,
    override: (draft) => run('人工接管', () => override.mutateAsync(draft), '已应用人工接管'),
    release: (draft) => run('释放接管', () => release.mutateAsync(draft), '已释放人工接管'),
    acknowledge: (draft) => run('确认事件', () => acknowledge.mutateAsync(draft), '已确认当前事件'),
  }
}
