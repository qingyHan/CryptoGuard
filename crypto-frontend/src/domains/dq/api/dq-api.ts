import type { HttpClient } from '@/shared/lib/http'

import {
  acknowledgeBody,
  overrideBody,
  releaseBody,
  type AcknowledgeDraft,
  type OverrideDraft,
  type ReleaseDraft,
} from '../model/commands'
import type { DqAutonomy, DqControlPatch } from '../model/control'
import { requestParams, type DqQuery } from '../model/quarantine'
import { suspectFrom, suspectParams, type SuspectQuery, type SuspectSnapshot } from '../model/suspect'
import {
  acknowledgementAnswerFrom,
  autonomyFrom,
  overrideAnswerFrom,
  workbenchFrom,
  type DqRead,
} from '../model/workbench'
import { dqEndpoints } from './endpoints'
import { nextObservation } from './observation-order'

export async function fetchWorkbench(
  http: HttpClient,
  query: DqQuery,
  signal: AbortSignal,
  now: () => number,
): Promise<DqRead> {
  const askedAt = now()
  const readSequence = nextObservation()
  const workbench = await http.send(dqEndpoints.quarantine, {
    signal,
    query: requestParams(query),
    parse: workbenchFrom,
  })
  return { askedAt, readSequence, workbench }
}

export async function fetchAutonomy(http: HttpClient, signal: AbortSignal): Promise<DqAutonomy> {
  const readSequence = nextObservation()
  const result = await http.send(dqEndpoints.autonomy, { signal, parse: autonomyFrom })
  return { ...result, readSequence }
}

export function fetchSuspects(http: HttpClient, query: SuspectQuery, signal: AbortSignal): Promise<SuspectSnapshot> {
  return http.send(dqEndpoints.suspects, { signal, query: suspectParams(query), parse: suspectFrom })
}

export function applyOverride(http: HttpClient, draft: OverrideDraft): Promise<DqControlPatch> {
  return http.send(dqEndpoints.override, { body: overrideBody(draft), parse: overrideAnswerFrom })
}

export function releaseOverride(http: HttpClient, draft: ReleaseDraft): Promise<DqControlPatch> {
  return http.send(dqEndpoints.release, { body: releaseBody(draft), parse: overrideAnswerFrom })
}

export function acknowledgeIncident(http: HttpClient, draft: AcknowledgeDraft): Promise<DqControlPatch> {
  return http.send(dqEndpoints.acknowledge, {
    body: acknowledgeBody(draft),
    parse: acknowledgementAnswerFrom,
  })
}
