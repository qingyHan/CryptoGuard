import { useMutation, useQuery, useQueryClient, type UseQueryResult } from '@tanstack/react-query'
import { useState } from 'react'

import { strategyMutations, strategyQueries, type Strategy } from '@/domains/strategy'
import { isAccessDenied, refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

/** `map` without the entry of `id`. */
function without<T>(map: ReadonlyMap<number, T>, id: number): Map<number, T> {
  const next = new Map(map)
  next.delete(id)
  return next
}

export interface Strategies {
  read: UseQueryResult<Strategy[]>
  /** The account may not read strategies: nothing is shown and nothing can be changed. */
  denied: boolean
  /** The list as shown: a switch being applied shows its new state at once. */
  list: readonly Strategy[] | undefined
  /** Rows whose switch is being applied. */
  switching: ReadonlySet<number>
  /** Why a row's last switch failed, by row. */
  switchFailures: ReadonlyMap<number, string>
  toggle: (strategy: Strategy, enabled: boolean) => void
}

/**
 * The strategies and their switches. A switch shows its new state at once and is undone if the
 * backend refuses it; the row says why. Once the account is refused, it stays refused — even through
 * other failures — until a read succeeds.
 */
export function useStrategies(platform: Platform): Strategies {
  const client = useQueryClient()
  const read = useQuery(strategyQueries.list(platform))
  const toggleMutation = useMutation(strategyMutations.toggle(platform))
  const [deniedAt, setDeniedAt] = useState<number | undefined>(undefined)
  const [pending, setPending] = useState<ReadonlyMap<number, boolean>>(new Map())
  const [failures, setFailures] = useState<ReadonlyMap<number, string>>(new Map())

  const refusedNow = read.isError && isAccessDenied(read.error)
  if (refusedNow && deniedAt !== read.errorUpdatedAt) setDeniedAt(read.errorUpdatedAt)
  if (!refusedNow && deniedAt !== undefined && read.dataUpdatedAt > deniedAt) setDeniedAt(undefined)
  const denied = refusedNow || (deniedAt !== undefined && read.dataUpdatedAt <= deniedAt)

  // Each switch awaits its own request: several rows may be switched at once, and a mutation's
  // per-call callbacks would only run for the latest of them.
  const apply = async (strategy: Strategy, enabled: boolean): Promise<void> => {
    try {
      await toggleMutation.mutateAsync({ id: strategy.id, enabled })
      client.setQueryData<Strategy[]>(strategyQueries.list(platform).queryKey, (list) =>
        list?.map((each) => (each.id === strategy.id ? { ...each, enabled } : each)),
      )
      void client.invalidateQueries({ queryKey: strategyQueries.list(platform).queryKey })
    } catch (error) {
      setFailures((current) =>
        new Map(current).set(strategy.id, `${enabled ? '启用' : '停用'}失败：${refusalText(error)}`),
      )
    } finally {
      setPending((current) => without(current, strategy.id))
    }
  }
  const toggle = (strategy: Strategy, enabled: boolean): void => {
    if (pending.has(strategy.id)) return
    setPending(new Map(pending).set(strategy.id, enabled))
    setFailures(without(failures, strategy.id))
    void apply(strategy, enabled)
  }

  const list = denied
    ? undefined
    : read.data?.map((each) => {
        const switching = pending.get(each.id)
        return switching === undefined ? each : { ...each, enabled: switching }
      })
  return { read, denied, list, switching: new Set(pending.keys()), switchFailures: failures, toggle }
}
