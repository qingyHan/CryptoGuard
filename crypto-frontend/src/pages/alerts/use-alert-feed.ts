import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { useState } from 'react'

import { alertQueries, briefPushOf, isAlertNamed, type AlertBrief, type AlertRecord } from '@/domains/alerts'
import { sessionQueries } from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { topics, useRealtimeHub, useRealtimeTopic } from '@/shared/lib/realtime'

/** Puts a pushed brief on every cached copy of the alert it names: list pages and the detail. */
function mergeBrief(client: QueryClient, alertId: string, brief: AlertBrief): void {
  const withBrief = (record: AlertRecord): AlertRecord =>
    isAlertNamed(record, alertId) ? { ...record, brief } : record
  client.setQueriesData<{ total: number; records: AlertRecord[] }>(
    { queryKey: [...alertQueries.workspace(), 'records'] },
    (page) => (page === undefined ? page : { ...page, records: page.records.map(withBrief) }),
  )
  client.setQueriesData<AlertRecord>({ queryKey: [...alertQueries.workspace(), 'record'] }, (record) =>
    record === undefined ? record : withBrief(record),
  )
}

/** The id an alert push carries, to count each new alert once. */
function pushedIdOf(message: unknown): string | undefined {
  if (typeof message !== 'object' || message === null) return undefined
  const id = 'alertId' in message ? message.alertId : 'id' in message ? message.id : undefined
  return typeof id === 'string' || typeof id === 'number' ? String(id) : undefined
}

export interface AlertFeed {
  /** Alerts pushed since the list was last refreshed, each counted once. */
  fresh: number
  /** Forgets the pushed alerts: the list is about to be read again. */
  clear: () => void
}

/**
 * The workspace's realtime feed. A new alert is announced, never put into the page being read; a brief
 * generated for an alert is merged into it wherever it is shown. The backend sends each alert to one
 * destination — the user's, the tenant's or the public one — so all three are followed.
 */
export function useAlertFeed(platform: Platform): AlertFeed {
  const hub = useRealtimeHub()
  const client = useQueryClient()
  const profile = useQuery(sessionQueries.me(platform)).data
  const scope = profile === undefined ? undefined : { tenantId: profile.tenantId, userId: profile.userId }
  const [pushed, setPushed] = useState<ReadonlySet<string>>(() => new Set())

  const onAlert = (message: unknown): void => {
    const id = pushedIdOf(message)
    if (id !== undefined) setPushed((current) => (current.has(id) ? current : new Set([...current, id])))
  }
  const onBrief = (message: unknown): void => {
    const push = briefPushOf(message)
    if (push !== undefined) mergeBrief(client, push.alertId, push.brief)
  }

  const scoped = scope !== undefined && scope.tenantId !== null
  useRealtimeTopic(hub, topics.alerts(), onAlert)
  useRealtimeTopic(hub, scoped ? topics.alerts(scope) : undefined, onAlert)
  useRealtimeTopic(hub, scoped ? topics.alerts(scope, true) : undefined, onAlert)
  useRealtimeTopic(hub, topics.alertBrief(), onBrief)
  useRealtimeTopic(hub, scoped ? topics.alertBrief(scope) : undefined, onBrief)
  useRealtimeTopic(hub, scoped ? topics.alertBrief(scope, true) : undefined, onBrief)

  return {
    fresh: pushed.size,
    clear: () => {
      setPushed(new Set())
    },
  }
}
