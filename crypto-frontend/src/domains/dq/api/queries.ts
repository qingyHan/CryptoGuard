import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { AcknowledgeDraft, OverrideDraft, ReleaseDraft } from '../model/commands'
import type { DqQuery } from '../model/quarantine'
import type { SuspectQuery } from '../model/suspect'
import {
  acknowledgeIncident,
  applyOverride,
  fetchAutonomy,
  fetchSuspects,
  fetchWorkbench,
  releaseOverride,
} from './dq-api'
import { DQ_REFRESH_MS } from './refresh-policy'

const dqKeys = {
  all: ['dq'] as const,
  workbench: (query: DqQuery) => [...dqKeys.all, 'workbench', query] as const,
  autonomy: () => [...dqKeys.all, 'autonomy'] as const,
  suspects: (query: SuspectQuery) => [...dqKeys.all, 'suspects', query] as const,
}

/**
 * The reads of the workbench. While a new query is read, the previous answer stands in for it (its
 * control plane and day summary do not depend on the conditions; the page shows none of its rows); a
 * failed refresh of the same query keeps the last answer. None is read on a timer while `paused` (the account was
 * refused it), and failures are not retried between refreshes.
 */
const workbenchQuery = (platform: Platform, query: DqQuery, paused: boolean) =>
  queryOptions({
    queryKey: dqKeys.workbench(query),
    queryFn: ({ signal }) => fetchWorkbench(clientOf(platform.transport), query, signal, Date.now),
    placeholderData: (previous) => previous,
    refetchInterval: paused ? false : DQ_REFRESH_MS,
    retry: false,
  })

const autonomyQuery = (platform: Platform, paused: boolean) =>
  queryOptions({
    queryKey: dqKeys.autonomy(),
    queryFn: ({ signal }) => fetchAutonomy(clientOf(platform.transport), signal),
    refetchInterval: paused ? false : DQ_REFRESH_MS,
    retry: false,
  })

const suspectsQuery = (platform: Platform, query: SuspectQuery, paused: boolean) =>
  queryOptions({
    queryKey: dqKeys.suspects(query),
    queryFn: ({ signal }) => fetchSuspects(clientOf(platform.transport), query, signal),
    refetchInterval: paused ? false : DQ_REFRESH_MS,
    retry: false,
  })

export const dqQueries = {
  /** The key every workbench read starts with, to update or read them all again after a write. */
  workbenches: () => [...dqKeys.all, 'workbench'] as const,
  workbench: workbenchQuery,
  autonomy: autonomyQuery,
  suspects: suspectsQuery,
}

const overrideMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ draft, operator }: { draft: OverrideDraft; operator: string }) =>
      applyOverride(clientOf(platform.transport), draft, operator),
  })

const releaseMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ draft, operator }: { draft: ReleaseDraft; operator: string }) =>
      releaseOverride(clientOf(platform.transport), draft, operator),
  })

const acknowledgeMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ draft, operator }: { draft: AcknowledgeDraft; operator: string }) =>
      acknowledgeIncident(clientOf(platform.transport), draft, operator),
  })

export const dqMutations = { override: overrideMutation, release: releaseMutation, acknowledge: acknowledgeMutation }
