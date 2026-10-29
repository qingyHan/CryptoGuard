import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import { useEffect, useRef, useState, type RefObject } from 'react'

import {
  dqQueries,
  incidentPushFrom,
  joinPatches,
  matches,
  mergeRows,
  rowFromPush,
  withPatch,
  withPushedRow,
  type DqAutonomy,
  type DqControl,
  type DqControlPatch,
  type DqQuery,
  type DqRead,
  type QuarantineRow,
  type SuspectSnapshot,
} from '@/domains/dq'
import { useRefusal } from '@/shared/lib/errors'
import { isRecord } from '@/shared/lib/fields'
import type { Platform } from '@/shared/lib/platform'
import { topics, useRealtimeHub, useRealtimeStatus, useRealtimeTopic, type RealtimeStatus } from '@/shared/lib/realtime'

/** The realtime link as this page sees it: the connection, its own subscriptions, and its own events. */
export interface DqLink {
  status: RealtimeStatus
  /** Both DQ topics are asked for on a live connection, and the backend refused neither. */
  subscribed: boolean
  /** When the last DQ push arrived on this page. */
  lastEventAt: number | undefined
}

export interface DqView {
  workbench: UseQueryResult<DqRead>
  autonomy: UseQueryResult<DqAutonomy>
  suspects: UseQueryResult<SuspectSnapshot>
  /** The account may not read the workbench or the autonomy check: nothing is shown, read or pushed. */
  denied: boolean
  /** The account may not read the suspects; the rest of the page stands. */
  suspectsDenied: boolean
  /** The suspects to show: none from before the page was last refused. */
  suspectData: SuspectSnapshot | undefined
  /** The control plane: the read with every push that arrived since it was asked for. */
  control: DqControl | undefined
  /** Pushed rows over read ones, under the query; none while the query's own rows are being read. */
  rows: readonly QuarantineRow[]
  /** The rows shown are those of an earlier query: this one's are being read, or failed. */
  rowsPending: boolean
  link: DqLink
  /** When the page was last refused; a write sent before it is not trusted. */
  deniedAt: RefObject<number | undefined>
}

interface Pushed {
  /** The query the rows were taken under: a new query starts with none. */
  key: string
  rows: readonly QuarantineRow[]
}

interface PushedPatch {
  at: number
  patch: DqControlPatch
}

/** Incident pushes kept until a read asked for after them makes them old news. */
const PATCH_LIMIT = 50

/**
 * The workbench's reads and pushes. The workbench and the autonomy check are read together; a refusal of
 * either refuses the page, which then reads nothing on a timer, subscribes to nothing and keeps nothing
 * pushed, until a read succeeds again. The suspects are refused on their own and only hide their own
 * section. Pushes are kept apart from the reads and laid over them: rows by their key, incident updates
 * field by field when they arrived after the read was asked for.
 */
export function useDq(platform: Platform, query: DqQuery, source: string | undefined): DqView {
  const hub = useRealtimeHub()
  const { status } = useRealtimeStatus(hub)
  // Not polled while refused: the refusal of the previous render decides this render's timer.
  const [paused, setPaused] = useState(false)
  const workbench = useQuery(dqQueries.workbench(platform, query, paused))
  const autonomy = useQuery(dqQueries.autonomy(platform, paused))
  const workbenchDenied = useRefusal(workbench)
  const autonomyDenied = useRefusal(autonomy)
  const denied = workbenchDenied || autonomyDenied
  if (denied !== paused) setPaused(denied)

  // When the page was last refused: a read or a write from before then is not shown.
  const refusedAt = denied
    ? Math.max(workbenchDenied ? workbench.errorUpdatedAt : 0, autonomyDenied ? autonomy.errorUpdatedAt : 0)
    : undefined
  const [lastDeniedAt, setLastDeniedAt] = useState<number | undefined>(undefined)
  if (refusedAt !== undefined && refusedAt !== lastDeniedAt) setLastDeniedAt(refusedAt)
  const deniedAt = useRef<number | undefined>(undefined)
  useEffect(() => {
    deniedAt.current = lastDeniedAt
  }, [lastDeniedAt])

  const [suspectsPaused, setSuspectsPaused] = useState(false)
  const suspects = useQuery({
    ...dqQueries.suspects(platform, { symbol: query.symbol, source }, suspectsPaused || denied),
    enabled: !denied,
  })
  const suspectsDenied = useRefusal(suspects)
  if (suspectsDenied !== suspectsPaused) setSuspectsPaused(suspectsDenied)

  const key = JSON.stringify(query)
  const [pushed, setPushed] = useState<Pushed>({ key, rows: [] })
  if (pushed.key !== key) setPushed({ key, rows: [] })
  const [patches, setPatches] = useState<readonly PushedPatch[]>([])
  const [lastEventAt, setLastEventAt] = useState<number | undefined>(undefined)
  // A refusal drops everything pushed so far; a failure of another kind keeps it.
  if (denied && (pushed.rows.length > 0 || patches.length > 0 || lastEventAt !== undefined)) {
    setPushed({ key, rows: [] })
    setPatches([])
    setLastEventAt(undefined)
  }

  const onRow = (message: unknown): void => {
    const row = isRecord(message) ? rowFromPush(message) : undefined
    setLastEventAt(Date.now())
    if (row === undefined || !matches(row, query)) return
    setPushed((current) => (current.key === key ? { key, rows: withPushedRow(current.rows, row) } : current))
  }
  const onIncident = (message: unknown): void => {
    const patch = incidentPushFrom(message)
    setLastEventAt(Date.now())
    if (patch === undefined) return
    const at = Date.now()
    setPatches((current) => [...current, { at, patch }].slice(-PATCH_LIMIT))
  }
  useRealtimeTopic(hub, denied ? undefined : topics.dqQuarantine(), onRow)
  useRealtimeTopic(hub, denied ? undefined : topics.dqIncident(), onIncident)

  const read = denied ? undefined : workbench.data
  const newer = read === undefined ? [] : patches.filter((each) => each.at >= read.askedAt)
  const control =
    read === undefined
      ? undefined
      : withPatch(
          read.workbench.control,
          newer.reduce<DqControlPatch>((joined, each) => joinPatches(joined, each.patch), {}),
        )
  const refused = hub.refused()
  const suspectData =
    denied || suspectsDenied || (lastDeniedAt !== undefined && suspects.dataUpdatedAt <= lastDeniedAt)
      ? undefined
      : suspects.data

  return {
    workbench,
    autonomy,
    suspects,
    denied,
    suspectsDenied: !denied && suspectsDenied,
    suspectData,
    control,
    rowsPending: workbench.isPlaceholderData,
    rows:
      read === undefined || workbench.isPlaceholderData
        ? []
        : mergeRows(
            read.workbench.rows.filter((row) => matches(row, query)),
            pushed.key === key ? pushed.rows : [],
          ),
    link: {
      status,
      subscribed:
        status === 'live' &&
        !denied &&
        !refused.includes(topics.dqQuarantine()) &&
        !refused.includes(topics.dqIncident()),
      lastEventAt: denied ? undefined : lastEventAt,
    },
    deniedAt,
  }
}
