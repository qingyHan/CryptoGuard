import type { HttpClient } from '@/shared/lib/http'

import {
  debugBarBody,
  paperAccountsFrom,
  paperDeletedOf,
  paperSnapshotFrom,
  paperStartBody,
  type DebugBar,
  type PaperAccountPage,
  type PaperDraft,
  type PaperSnapshot,
} from '../model/paper'
import { backtestEndpoints, paperEndpoints } from './endpoints'

/** The most accounts the list reads at once; the backend allows up to 100 a page. */
const PAPER_LIST_SIZE = 100

export function fetchPaperAccounts(http: HttpClient, signal: AbortSignal): Promise<PaperAccountPage> {
  return http.send(paperEndpoints.list, {
    signal,
    query: { current: 1, size: PAPER_LIST_SIZE },
    parse: paperAccountsFrom,
  })
}

export function stopPaperAccount(http: HttpClient, accountId: string): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.stop, { params: { accountId }, parse: paperSnapshotFrom })
}

export function deletePaperAccount(http: HttpClient, accountId: string): Promise<undefined> {
  return http.send(paperEndpoints.remove, { params: { accountId }, parse: paperDeletedOf })
}

export function startPaperAccount(http: HttpClient, draft: PaperDraft): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.start, { body: paperStartBody(draft), parse: paperSnapshotFrom })
}

export function fetchPaperAccount(http: HttpClient, accountId: string, signal: AbortSignal): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.account, { signal, params: { accountId }, parse: paperSnapshotFrom })
}

/**
 * Advances through a bounded sequence of closed bars in the account's interval. The backend reports
 * partial recovery or a gap; a manual account's past instructions are not invented during recovery.
 */
export function feedRealtimeBar(
  http: HttpClient,
  accountId: string,
  interval: string,
  signal: AbortSignal,
): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.feedRealtime, {
    signal,
    params: { accountId },
    body: { interval },
    parse: paperSnapshotFrom,
  })
}

export function feedDebugBar(
  http: HttpClient,
  accountId: string,
  bar: DebugBar,
  interval: string,
  at: number,
  signal: AbortSignal,
): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.feedBar, {
    signal,
    params: { accountId },
    body: debugBarBody(bar, interval, at),
    parse: paperSnapshotFrom,
  })
}

/** The paper account continuing a stored run; nothing is sent but the run's id. */
export function paperFromRun(http: HttpClient, runId: string): Promise<PaperSnapshot> {
  return http.send(backtestEndpoints.toPaper, { params: { runId }, parse: paperSnapshotFrom })
}
