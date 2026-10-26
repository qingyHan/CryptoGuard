/**
 * Composition root of the tab's session and HTTP client: the only place that knows both
 * shared/lib/session and the session domain, so neither depends on the other.
 */
import type { QueryClient } from '@tanstack/react-query'

import { sessionQueries } from '@/domains/session'
import { createHttpClient, sendBeacon, transportOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'
import { lazyStompConnections, type OpenConnection } from '@/shared/lib/realtime'
import { createSession, type InvalidationReason, type Renewal, type SessionOptions } from '@/shared/lib/session'
import { sessionMarkerStore } from '@/shared/lib/storage'
import { reportFrontendErrorsTo } from '@/shared/lib/telemetry'

export interface PlatformOptions {
  /** Cross-tab coordination; the defaults use the browser's BroadcastChannel and Web Locks. */
  channel?: SessionOptions['channel']
  locks?: SessionOptions['locks']
  /** Opens realtime connections; by default STOMP over the backend's WebSocket endpoint. */
  realtime?: OpenConnection
}

/** The backend's SockJS endpoint `/ws` also serves plain WebSocket at `/ws/websocket`, same origin. */
function realtimeUrl(): string {
  return `${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/ws/websocket`
}

/** Frontend error reports go to the configured address, if the build names one; otherwise nowhere. */
export function reportErrorsTo(address: string | undefined): void {
  reportFrontendErrorsTo(
    address === undefined
      ? undefined
      : (record) => {
          sendBeacon(address, record)
        },
  )
}

export function createPlatform(queryClient: QueryClient, options: PlatformOptions = {}): Platform {
  // The session renews through the client and the client reads the session. `renew` is declared below
  // and only ever called by a request, so the client exists by then.
  const session = createSession({
    ...(options.channel === undefined ? {} : { channel: options.channel }),
    ...(options.locks === undefined ? {} : { locks: options.locks }),
    marker: sessionMarkerStore(),
    refresh: (signal) => renew(signal),
  })
  const http = createHttpClient({ session })

  /** Renews through the query cache; when the session aborts, the request on the wire is cancelled. */
  async function renew(signal: AbortSignal): Promise<Renewal | null> {
    const renewal = sessionQueries.renewal(http)
    const cancel = (): void => {
      void queryClient.cancelQueries({ queryKey: renewal.queryKey })
    }
    signal.addEventListener('abort', cancel)
    try {
      return await queryClient.query(renewal)
    } finally {
      signal.removeEventListener('abort', cancel)
    }
  }

  return {
    session,
    transport: transportOf(http),
    openRealtime: options.realtime ?? lazyStompConnections(realtimeUrl()),
  }
}

/**
 * Where a tab goes when its session ends here: the sign-in page, saying why, and keeping the page the
 * user was on — or, when already on the sign-in page, the destination it already had. A full
 * navigation, so no state of the old session survives in memory.
 */
export function invalidatedDestination(
  reason: InvalidationReason,
  current: { pathname: string; search: string },
): string {
  const search = new URLSearchParams({ reason })
  // `/LOGIN` and `/login/` are the sign-in page too (the router matches paths case-insensitively).
  const onLoginPage = current.pathname.replace(/\/+$/, '').toLowerCase() === '/login'
  const destination = onLoginPage
    ? new URLSearchParams(current.search).get('redirect')
    : `${current.pathname}${current.search}`
  if (destination !== null && destination !== '') search.set('redirect', destination)
  return `/login?${search.toString()}`
}
