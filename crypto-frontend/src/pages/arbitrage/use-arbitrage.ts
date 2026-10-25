import { useQuery, useQueryClient, type UseQueryResult } from '@tanstack/react-query'
import { useState } from 'react'

import {
  arbitrageQueries,
  matches,
  mergeLive,
  opportunityFromPush,
  ROW_LIMIT,
  type ArbitrageQuery,
  type ArbitrageSnapshot,
  type Opportunity,
} from '@/domains/arbitrage'
import { sessionQueries } from '@/domains/session'
import { useRefusal } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { topics, useRealtimeHub, useRealtimeStatus, useRealtimeTopic } from '@/shared/lib/realtime'

export interface ArbitrageView {
  read: UseQueryResult<ArbitrageSnapshot>
  /** The account may not read opportunities; nothing read or pushed is shown. */
  denied: boolean
  /** The rows to show: pushed ones over read ones, under the query's conditions. */
  items: readonly Opportunity[]
  /** When the newest pushed opportunity was detected. */
  lastPushAt: number | undefined
  /** Pushes are arriving. */
  live: boolean
}

interface Pushed {
  /** The query they were taken under: a new query starts with none. */
  key: string
  items: readonly Opportunity[]
  lastAt: number | undefined
}

/**
 * The opportunities of a query, read and pushed. Pushes are kept apart from the read snapshot and laid
 * over it, so one arriving while a read is under way is applied when the read lands and wins over the
 * read copy of the same opportunity; a new query drops them. Once the account is refused, it stays
 * refused — even through other failures — until a read succeeds: nothing is subscribed or polled for
 * meanwhile.
 */
export function useArbitrage(platform: Platform, query: ArbitrageQuery): ArbitrageView {
  const hub = useRealtimeHub()
  const client = useQueryClient()
  const live = useRealtimeStatus(hub).status === 'live'
  const profile = useQuery(sessionQueries.me(platform)).data
  // Not polled while refused: the refusal of the previous render decides this render's timer.
  const [paused, setPaused] = useState(false)
  const options = arbitrageQueries.opportunities(platform, query, live, paused)
  const read = useQuery(options)
  const denied = useRefusal(read)
  if (denied !== paused) setPaused(denied)

  const key = JSON.stringify(query)
  const [pushed, setPushed] = useState<Pushed>({ key, items: [], lastAt: undefined })
  if (pushed.key !== key) setPushed({ key, items: [], lastAt: undefined })

  const onPush = (message: unknown): void => {
    const item = opportunityFromPush(message)
    if (item === undefined || !matches(item, query)) return
    // A main-pipeline push carries no spread: the read brings it.
    if (item.spreadMissing) void client.invalidateQueries({ queryKey: options.queryKey })
    setPushed((current) =>
      current.key === key
        ? {
            key,
            items: [item, ...current.items.filter((each) => each.key !== item.key)].slice(0, ROW_LIMIT),
            lastAt: item.detectedAt ?? Date.now(),
          }
        : current,
    )
  }
  // The backend publishes an event with a tenant on that tenant's topic, and one without on the public one.
  const tenantId = profile?.tenantId ?? null
  const scope = profile === undefined || tenantId === null ? undefined : { tenantId, userId: profile.userId }
  useRealtimeTopic(hub, denied ? undefined : topics.arbitrage(), onPush)
  useRealtimeTopic(hub, denied || scope === undefined ? undefined : topics.arbitrage(scope), onPush)

  const current = pushed.key === key ? pushed : { items: [], lastAt: undefined }
  const readItems = denied ? [] : (read.data?.items ?? []).filter((item) => matches(item, query))
  return {
    read,
    denied,
    items: denied ? [] : mergeLive(readItems, current.items),
    lastPushAt: denied ? undefined : current.lastAt,
    live,
  }
}
