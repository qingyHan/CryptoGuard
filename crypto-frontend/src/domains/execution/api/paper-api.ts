import type { HttpClient } from '@/shared/lib/http'

import {
  debugBarBody,
  paperSnapshotFrom,
  paperStartBody,
  type DebugBar,
  type PaperDraft,
  type PaperSnapshot,
} from '../model/paper'
import { backtestEndpoints, paperEndpoints } from './endpoints'

export function startPaperAccount(http: HttpClient, draft: PaperDraft): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.start, { body: paperStartBody(draft), parse: paperSnapshotFrom })
}

export function fetchPaperAccount(http: HttpClient, accountId: string, signal: AbortSignal): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.account, { signal, params: { accountId }, parse: paperSnapshotFrom })
}

/** Moves the account to the newest live bar of `interval`; the backend decides the signal (always HOLD). */
export function feedRealtimeBar(
  http: HttpClient,
  accountId: string,
  interval: string,
  signal: AbortSignal,
): Promise<PaperSnapshot> {
  return http.send(paperEndpoints.feedRealtime, {
    signal,
    params: { accountId },
    body: { interval, signalSource: 'SYSTEM' },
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
