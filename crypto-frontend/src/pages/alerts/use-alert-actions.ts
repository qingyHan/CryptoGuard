import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'

import { alertMutations, alertQueries, batchText, unreadAlertCountQuery, type BatchOutcome } from '@/domains/alerts'
import { isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

/** What the last action did, said once where the reader is looking. */
interface ActionNotice {
  tone: 'ok' | 'warning'
  text: string
}

export interface AlertActions {
  notice: ActionNotice | undefined
  dismissNotice: () => void
  /** Any write is under way: actions wait. */
  busy: boolean
  acknowledge: (recordId: number) => Promise<boolean>
  resolve: (recordId: number) => Promise<boolean>
  remove: (recordId: number) => Promise<boolean>
  acknowledgeMany: (recordIds: readonly number[]) => Promise<boolean>
  resolveMany: (recordIds: readonly number[]) => Promise<boolean>
  removeMany: (recordIds: readonly number[]) => Promise<boolean>
  purgeExpired: () => Promise<boolean>
}

/** Why an action failed, in words: no access is not a failure of the service. */
const failureText = (action: string, error: unknown): string =>
  isAccessDenied(error) ? `${action}失败：当前账号无权执行此操作` : `${action}失败，请稍后重试`

/**
 * The workspace's writes. Each one says what it did — batches by the backend's real count — and then
 * reads the list, the counts and the open backlog again; none changes what is shown before the backend
 * confirms.
 */
export function useAlertActions(platform: Platform): AlertActions {
  const client = useQueryClient()
  const [notice, setNotice] = useState<ActionNotice | undefined>(undefined)
  const acknowledge = useMutation(alertMutations.acknowledge(platform))
  const resolve = useMutation(alertMutations.resolve(platform))
  const remove = useMutation(alertMutations.remove(platform))
  const acknowledgeMany = useMutation(alertMutations.acknowledgeMany(platform))
  const resolveMany = useMutation(alertMutations.resolveMany(platform))
  const removeMany = useMutation(alertMutations.removeMany(platform))
  const purge = useMutation(alertMutations.purgeExpired(platform))

  const refresh = async (): Promise<void> => {
    await Promise.all([
      client.invalidateQueries({ queryKey: alertQueries.workspace() }),
      client.invalidateQueries({ queryKey: unreadAlertCountQuery(platform).queryKey }),
      client.invalidateQueries({ queryKey: alertQueries.backlog(platform).queryKey }),
      // The overview's latest alerts show read and handled alerts too.
      client.invalidateQueries({ queryKey: alertQueries.allLatest() }),
    ])
  }

  /** Runs `write`, says `done` or why it failed, and reads everything again either way. */
  const run = async <T>(
    action: string,
    write: () => Promise<T>,
    done: (result: T) => ActionNotice,
  ): Promise<boolean> => {
    setNotice(undefined)
    try {
      setNotice(done(await write()))
      return true
    } catch (error) {
      setNotice({ tone: 'warning', text: failureText(action, error) })
      return false
    } finally {
      await refresh()
    }
  }
  const counted =
    (action: string) =>
    (outcome: BatchOutcome): ActionNotice =>
      batchText(action, outcome)

  return {
    notice,
    dismissNotice: () => {
      setNotice(undefined)
    },
    busy: [acknowledge, resolve, remove, acknowledgeMany, resolveMany, removeMany, purge].some(
      (each) => each.isPending,
    ),
    acknowledge: (recordId) =>
      run(
        '确认',
        () => acknowledge.mutateAsync(recordId),
        () => ({ tone: 'ok', text: '已确认，并计为已读' }),
      ),
    resolve: (recordId) =>
      run(
        '解除',
        () => resolve.mutateAsync(recordId),
        () => ({ tone: 'ok', text: '预警已解除' }),
      ),
    remove: (recordId) =>
      run(
        '删除',
        () => remove.mutateAsync(recordId),
        () => ({ tone: 'ok', text: '预警已删除' }),
      ),
    acknowledgeMany: (recordIds) => run('批量确认', () => acknowledgeMany.mutateAsync(recordIds), counted('确认')),
    resolveMany: (recordIds) => run('批量解除', () => resolveMany.mutateAsync(recordIds), counted('解除')),
    removeMany: (recordIds) => run('批量删除', () => removeMany.mutateAsync(recordIds), counted('删除')),
    purgeExpired: () =>
      run(
        '清理过期预警',
        () => purge.mutateAsync(),
        (deleted) => ({ tone: 'ok', text: `已清理 ${String(deleted)} 条过期预警` }),
      ),
  }
}
