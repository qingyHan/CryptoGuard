import { useMutation, useQuery, useQueryClient, type UseQueryResult } from '@tanstack/react-query'
import { useEffect, useState } from 'react'

import { strategyMutations, strategyQueries, type Strategy } from '@/domains/strategy'
import { refusalText, useRefusal } from '@/shared/lib/errors'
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
  evaluationTime: number
  refresh: () => void
  reconcile: (update: (list: Strategy[]) => Strategy[]) => void
  toggle: (strategy: Strategy, enabled: boolean) => void
}

/**
 * The strategies and their switches. A switch shows its new state at once and is undone if the
 * backend refuses it; the row says why. Once the account is refused, it stays refused — even through
 * other failures — until a read succeeds.
 */
export function useStrategies(platform: Platform): Strategies {
  const client = useQueryClient()
  const query = strategyQueries.list(platform)
  const read = useQuery(query)
  const toggleMutation = useMutation(strategyMutations.toggle(platform))
  const [pending, setPending] = useState<ReadonlyMap<number, boolean>>(new Map())
  const [failures, setFailures] = useState<ReadonlyMap<number, string>>(new Map())
  const [evaluationTime, setEvaluationTime] = useState(Date.now)

  const denied = useRefusal(read)
  // Include filtered-out strategies so a filter change cannot bring back an expired observation.
  const nextExpiry = (read.isError ? undefined : read.data)?.reduce((next, each) => {
    const validUntil = each.evaluation?.validUntil
    return validUntil !== undefined && validUntil > evaluationTime ? Math.min(next, validUntil) : next
  }, Infinity)
  useEffect(() => {
    if (nextExpiry === undefined || !Number.isFinite(nextExpiry)) return undefined
    const timer = setTimeout(
      () => {
        setEvaluationTime(Math.max(nextExpiry, Date.now()))
      },
      Math.max(0, nextExpiry - Date.now()),
    )
    return () => {
      clearTimeout(timer)
    }
  }, [nextExpiry])
  const refresh = (): void => {
    void client.invalidateQueries({ queryKey: query.queryKey })
  }
  const reconcile = (update: (list: Strategy[]) => Strategy[]): void => {
    // A cache write would mark a failed read successful and could lift a read refusal.
    if (client.getQueryState(query.queryKey)?.status === 'success') {
      client.setQueryData<Strategy[]>(query.queryKey, (list) => (list === undefined ? undefined : update(list)))
    }
    refresh()
  }

  // Each switch awaits its own request: several rows may be switched at once, and a mutation's
  // per-call callbacks would only run for the latest of them.
  const apply = async (strategy: Strategy, enabled: boolean): Promise<void> => {
    try {
      await toggleMutation.mutateAsync({ id: strategy.id, enabled })
      reconcile((list) =>
        list.map((each) => (each.id === strategy.id ? { ...each, enabled, evaluation: undefined } : each)),
      )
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
  return {
    read,
    denied,
    list,
    switching: new Set(pending.keys()),
    switchFailures: failures,
    evaluationTime,
    refresh,
    reconcile,
    toggle,
  }
}
