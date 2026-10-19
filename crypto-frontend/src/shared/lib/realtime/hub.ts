/**
 * The tab's single realtime connection to the backend's STOMP broker, outside React.
 *
 * - States: `idle` (not started), `connecting`, `live`, `reconnecting` (retrying after a drop),
 *   `offline` (four retries in a row failed; still retrying every 30 s), `unauthorized` (the backend
 *   refused the token and the renewal was refused too; no more retries until the page signs in again).
 *   A renewal that could not reach the backend is a network failure: the hub keeps retrying.
 * - Every (re)connection reads the current access token, so a renewed token is used at once.
 * - Subscriptions are counted per destination: the first subscriber subscribes at the broker, the last
 *   one to leave unsubscribes, and every counted destination is subscribed again after a reconnect.
 * - A subscription the backend refuses tears down the whole connection (WebSocketConfig); such a
 *   destination is set aside so the hub does not reconnect into the same refusal forever.
 * - The time of the last message is reported at most once a second, as the interface reads it in seconds.
 * - Messages are JSON; a handler that throws does not stop the others (its error is rethrown on its
 *   with `reportError`, where the page's error handling sees it).
 */

export type RealtimeStatus = 'idle' | 'connecting' | 'live' | 'reconnecting' | 'offline' | 'unauthorized'

/** Why a connection ended, as the transport saw it. */
export type CloseReason =
  | { kind: 'network' }
  | { kind: 'unauthorized' }
  /** The backend refused a subscription; the destination is known when the error names it. */
  | { kind: 'refused'; destination: string | undefined }

export interface ConnectionHandlers {
  onConnected: () => void
  onClosed: (reason: CloseReason) => void
}

/** One attempt at a connection; the hub opens a new one for every retry. */
interface Connection {
  subscribe: (destination: string, onBody: (body: string) => void) => { unsubscribe: () => void }
  close: () => void
}

export type OpenConnection = (headers: Readonly<Record<string, string>>, handlers: ConnectionHandlers) => Connection

export interface RealtimeHubOptions {
  open: OpenConnection
  /** The current access token, read before every connection. */
  token: () => string | undefined
  /** Renews the access token: `unavailable` when the backend could not be asked, which a retry may get past. */
  renew: () => Promise<'renewed' | 'rejected' | 'unavailable'>
  random?: () => number
  now?: () => number
}

export interface RealtimeHub {
  status: () => RealtimeStatus
  /** When the last message arrived (epoch ms), if any did. */
  lastMessageAt: () => number | undefined
  /** Destinations the backend refused during this page's life. */
  refused: () => readonly string[]
  start: () => void
  stop: () => void
  /** Counts a subscriber of `destination`; the returned function removes it (once). */
  subscribe: (destination: string, onMessage: (message: unknown) => void) => () => void
  /** Called when the status, the last-message time or the refused list changes. */
  onChange: (listener: () => void) => () => void
}

/** Retries in a row after which the link is reported offline rather than reconnecting. */
const OFFLINE_AFTER = 4
const FIRST_DELAY_MS = 3_000
const MAX_DELAY_MS = 30_000
/** The last-message time moves on in steps of this much, so a busy feed does not re-render every reader. */
const LAST_MESSAGE_STEP_MS = 1_000

interface Entry {
  handlers: Set<(message: unknown) => void>
  handle: { unsubscribe: () => void } | undefined
}

export function createRealtimeHub(options: RealtimeHubOptions): RealtimeHub {
  const random = options.random ?? Math.random
  const now = options.now ?? Date.now
  const entries = new Map<string, Entry>()
  const refusedDestinations = new Set<string>()
  const listeners = new Set<() => void>()
  let status: RealtimeStatus = 'idle'
  let lastMessageAt: number | undefined
  let connection: Connection | undefined
  let retryTimer: ReturnType<typeof setTimeout> | undefined
  let failures = 0
  let renewedForThisFailure = false
  // Bumped on every new attempt and on stop, so callbacks of an abandoned attempt are ignored.
  let attempt = 0

  const notify = (): void => {
    for (const listener of listeners) listener()
  }
  const setStatus = (next: RealtimeStatus): void => {
    if (next === status) return
    status = next
    notify()
  }

  const deliver = (entry: Entry, body: string): void => {
    let message: unknown
    try {
      message = JSON.parse(body) as unknown
    } catch {
      return
    }
    const at = now()
    if (lastMessageAt === undefined || at - lastMessageAt >= LAST_MESSAGE_STEP_MS) {
      lastMessageAt = at
      notify()
    }
    for (const handler of entry.handlers) {
      try {
        handler(message)
      } catch (error) {
        reportError(error)
      }
    }
  }

  const subscribeAtBroker = (destination: string, entry: Entry): void => {
    if (connection === undefined || status !== 'live' || refusedDestinations.has(destination)) return
    entry.handle = connection.subscribe(destination, (body) => {
      deliver(entry, body)
    })
  }

  const scheduleRetry = (): void => {
    failures += 1
    setStatus(failures >= OFFLINE_AFTER ? 'offline' : 'reconnecting')
    const delay = Math.min(MAX_DELAY_MS, FIRST_DELAY_MS * 2 ** (failures - 1)) * (1 + random() * 0.3)
    retryTimer = setTimeout(() => {
      retryTimer = undefined
      void connect()
    }, delay)
  }

  const closed = (reason: CloseReason, current: number): void => {
    if (current !== attempt) return
    connection = undefined
    for (const entry of entries.values()) entry.handle = undefined
    if (reason.kind === 'unauthorized') {
      // The token may have expired since the page loaded: renew once, then connect again at once.
      if (!renewedForThisFailure) {
        renewedForThisFailure = true
        void renewThenConnect(current)
        return
      }
      setStatus('unauthorized')
      return
    }
    if (reason.kind === 'refused' && reason.destination !== undefined) {
      refusedDestinations.add(reason.destination)
      notify()
    }
    scheduleRetry()
  }

  async function renewThenConnect(current: number): Promise<void> {
    const outcome = await options.renew()
    if (current !== attempt) return
    if (outcome === 'renewed') {
      await connect()
      return
    }
    if (outcome === 'rejected') {
      setStatus('unauthorized')
      return
    }
    // Not refused, only unanswered: retry later, renewing again if the token is refused again.
    renewedForThisFailure = false
    scheduleRetry()
  }

  async function connect(): Promise<void> {
    attempt += 1
    const current = attempt
    let token = options.token()
    if (token === undefined) {
      const outcome = await options.renew()
      if (current !== attempt) return
      if (outcome === 'unavailable') {
        scheduleRetry()
        return
      }
      token = outcome === 'renewed' ? options.token() : undefined
      if (token === undefined) {
        setStatus('unauthorized')
        return
      }
    }
    setStatus(failures === 0 ? 'connecting' : status === 'offline' ? 'offline' : 'reconnecting')
    connection = options.open(
      { Authorization: `Bearer ${token}` },
      {
        onConnected: () => {
          if (current !== attempt) return
          failures = 0
          renewedForThisFailure = false
          setStatus('live')
          for (const [destination, entry] of entries) subscribeAtBroker(destination, entry)
        },
        onClosed: (reason) => {
          closed(reason, current)
        },
      },
    )
  }

  return {
    status: () => status,
    lastMessageAt: () => lastMessageAt,
    refused: () => [...refusedDestinations],
    start: () => {
      if (status !== 'idle') return
      failures = 0
      renewedForThisFailure = false
      void connect()
    },
    stop: () => {
      attempt += 1
      if (retryTimer !== undefined) clearTimeout(retryTimer)
      retryTimer = undefined
      connection?.close()
      connection = undefined
      for (const entry of entries.values()) entry.handle = undefined
      setStatus('idle')
    },
    subscribe: (destination, onMessage) => {
      let entry = entries.get(destination)
      if (entry === undefined) {
        entry = { handlers: new Set(), handle: undefined }
        entries.set(destination, entry)
        subscribeAtBroker(destination, entry)
      }
      const handler = (message: unknown): void => {
        onMessage(message)
      }
      entry.handlers.add(handler)
      const counted = entry
      let removed = false
      return () => {
        if (removed) return
        removed = true
        counted.handlers.delete(handler)
        if (counted.handlers.size === 0) {
          counted.handle?.unsubscribe()
          entries.delete(destination)
        }
      }
    },
    onChange: (listener) => {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
  }
}
