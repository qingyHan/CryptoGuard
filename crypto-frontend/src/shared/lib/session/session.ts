/**
 * The tab's authentication state: an access token and the identity it belongs to, held only in
 * memory; a revision that changes whenever the identity in this tab may have changed; and the
 * renewal of the token through the HttpOnly refresh cookie.
 *
 * - Renewal is single-flight within the tab. Renewal and sign-in are serialised across tabs with a
 *   Web Lock: the refresh cookie is rotated on every use and is valid once, so two tabs using it at
 *   the same moment would invalidate each other, and a late renewal could put back a cookie that
 *   another tab's sign-in had just replaced. Renewal is not broadcast; each tab keeps its own token.
 * - After a renewal fails, whether rejected or not answered, further attempts are refused for a
 *   cool-down period: the backend shares one per-IP rate limit between sign-in and renewal.
 * - Signing in or out is broadcast to the other tabs, which drop their token and, if they had a
 *   session, report the change once; signing out is reported to this tab's own listeners as well.
 *   Messages carry only their type, never a token.
 * - A renewal that comes back for another user (another tab switched accounts and its message has not
 *   arrived yet) is not stored: the session reports `session-changed` instead.
 * - A response that arrives after the identity changed must not bring the old identity back: callers
 *   read `revision()` before a request and pass it on, and a renewal started under an older revision
 *   is discarded and aborted.
 */

export type InvalidationReason = 'session-changed' | 'signed-out'

/** A renewed token, and the user it was issued for when the backend says so. */
export interface Renewal {
  token: string
  subject: number | undefined
}

export interface Session {
  /** The current access token, if any. */
  token(): string | undefined
  /** This tab's session revision; it changes on sign-in, sign-out and invalidation. */
  revision(): number
  /** Stores a token for `subject` obtained under `expectedRevision`; throws SessionChangedError if the session changed since. */
  signIn(token: string, subject: number, expectedRevision: number): void
  /**
   * Forgets the token locally, tells the other tabs, and reports `signed-out` to this tab's listeners.
   * Signing out at the backend is the caller's concern.
   */
  signOut(): void
  /** Renews the token once (shared by concurrent callers); resolves whether the tab now holds a token. */
  refreshOnce(): Promise<boolean>
  /** Drops a token the backend refused, unless the session moved on since it was used. */
  discard(token: string, revision: number): void
  /**
   * Runs `work` while no other tab (and no renewal in this tab) is using the refresh cookie. The lock is
   * not re-entrant: while `work` runs, renewal in this tab resolves false at once instead of waiting for
   * the lock `work` holds, and a nested `exclusive` call rejects.
   */
  exclusive<T>(work: () => Promise<T>): Promise<T>
  /** Called once when the session ends here (see above); returns a function that stops listening. */
  onInvalidated(listener: (reason: InvalidationReason) => void): () => void
  dispose(): void
}

interface BroadcastChannelLike {
  postMessage(message: unknown): void
  addEventListener(type: 'message', listener: (event: { data: unknown }) => void): void
  removeEventListener(type: 'message', listener: (event: { data: unknown }) => void): void
  close(): void
}

interface LockManagerLike {
  request<T>(name: string, callback: () => Promise<T>): Promise<T>
}

export interface SessionOptions {
  /** Obtains a new access token from the refresh cookie; null when the backend rejects the renewal. */
  refresh: (signal: AbortSignal) => Promise<Renewal | null>
  /** Defaults to the `cg-session` BroadcastChannel; null disables cross-tab messages. */
  channel?: BroadcastChannelLike | null
  /** Defaults to `navigator.locks`; null serialises within this tab only. */
  locks?: LockManagerLike | null
  now?: () => number
  /** Cool-down after a failed renewal, in ms; at least 1000. */
  cooldownMs?: number
}

/** A token or identity obtained for a session that has since changed; it was not stored. */
export class SessionChangedError extends Error {
  constructor() {
    super('The session changed while the request was in flight.')
    this.name = 'SessionChangedError'
  }
}

const CHANNEL_NAME = 'cg-session'
const REFRESH_LOCK = 'cg-session-refresh'
const DEFAULT_COOLDOWN_MS = 30_000
const MIN_COOLDOWN_MS = 1000

type Message = { type: 'signed-in' } | { type: 'signed-out' }

const isMessage = (data: unknown): data is Message =>
  typeof data === 'object' &&
  data !== null &&
  'type' in data &&
  (data.type === 'signed-in' || data.type === 'signed-out')

function defaultChannel(): BroadcastChannelLike | null {
  return typeof BroadcastChannel === 'function' ? new BroadcastChannel(CHANNEL_NAME) : null
}

function defaultLocks(): LockManagerLike | null {
  // Web Locks are missing in older browsers and in jsdom; the work is then serialised within the tab.
  if (typeof navigator === 'undefined' || !('locks' in navigator)) return null
  return { request: (name, callback) => navigator.locks.request(name, callback) }
}

/** Runs tasks one after another; the stand-in for a lock when Web Locks are unavailable. */
function createQueue(): LockManagerLike {
  let tail: Promise<void> = Promise.resolve()
  return {
    request<T>(_name: string, callback: () => Promise<T>): Promise<T> {
      const run = (async (): Promise<T> => {
        await tail
        return callback()
      })()
      tail = run.then(
        () => undefined,
        () => undefined,
      )
      return run
    },
  }
}

export function createSession(options: SessionOptions): Session {
  const channel = options.channel === undefined ? defaultChannel() : options.channel
  const locks = (options.locks === undefined ? defaultLocks() : options.locks) ?? createQueue()
  const now = options.now ?? Date.now
  const cooldownMs = Math.max(MIN_COOLDOWN_MS, options.cooldownMs ?? DEFAULT_COOLDOWN_MS)

  let accessToken: string | undefined
  let subject: number | undefined
  let revision = 0
  let coolingUntil = 0
  let inFlight: Promise<boolean> | undefined
  let renewal: AbortController | undefined
  let invalidated = false
  /** Whether this tab is running `exclusive` work, which holds the refresh lock. */
  let holdingLock = false
  const listeners = new Set<(reason: InvalidationReason) => void>()

  /** Ends the current identity in this tab: later responses obtained under it are discarded. */
  const forget = (): void => {
    accessToken = undefined
    subject = undefined
    revision += 1
    coolingUntil = 0
    renewal?.abort()
    renewal = undefined
    inFlight = undefined
  }

  /** Reports the end of this tab's session once, until the next sign-in. */
  const invalidate = (reason: InvalidationReason): void => {
    if (invalidated) return
    invalidated = true
    for (const listener of listeners) listener(reason)
  }

  const onMessage = (event: { data: unknown }): void => {
    if (!isMessage(event.data)) return
    const hadSession = accessToken !== undefined || subject !== undefined
    forget()
    // A tab that had no session (the sign-in page, say) has nothing to clear or report.
    if (hadSession) invalidate(event.data.type === 'signed-in' ? 'session-changed' : 'signed-out')
  }
  channel?.addEventListener('message', onMessage)

  // BroadcastChannel.postMessage takes no target origin (that is window.postMessage), so the lint rule
  // asking for one is off for this module in .oxlintrc.json.
  const broadcast = (message: Message): void => {
    channel?.postMessage(message)
  }

  const renew = async (): Promise<boolean> => {
    const startedAt = revision
    const controller = new AbortController()
    renewal = controller
    const attempt = async (): Promise<boolean> => {
      if (revision !== startedAt) return accessToken !== undefined
      if (now() < coolingUntil) return false
      try {
        const renewed = await options.refresh(controller.signal)
        if (revision !== startedAt) return accessToken !== undefined
        if (renewed === null) {
          accessToken = undefined
          coolingUntil = now() + cooldownMs
          return false
        }
        if (subject !== undefined && renewed.subject !== undefined && renewed.subject !== subject) {
          forget()
          invalidate('session-changed')
          return false
        }
        accessToken = renewed.token
        subject = renewed.subject ?? subject
        coolingUntil = 0
        return true
      } catch {
        if (revision !== startedAt) return accessToken !== undefined
        accessToken = undefined
        coolingUntil = now() + cooldownMs
        return false
      }
    }
    return locks.request(REFRESH_LOCK, attempt)
  }

  return {
    token: () => accessToken,
    revision: () => revision,
    signIn(token, signedInSubject, expectedRevision) {
      if (expectedRevision !== revision) throw new SessionChangedError()
      forget()
      accessToken = token
      subject = signedInSubject
      invalidated = false
      broadcast({ type: 'signed-in' })
    },
    signOut() {
      forget()
      broadcast({ type: 'signed-out' })
      invalidate('signed-out')
    },
    refreshOnce() {
      // Waiting for the lock this tab already holds would never end; during a sign-in there is nothing
      // to renew anyway, since the identity is about to change.
      if (holdingLock) return Promise.resolve(false)
      if (inFlight !== undefined) return inFlight
      if (now() < coolingUntil) return Promise.resolve(false)
      const current = renew().finally(() => {
        if (inFlight === current) inFlight = undefined
      })
      inFlight = current
      return current
    },
    discard(token, atRevision) {
      if (atRevision === revision && accessToken === token) accessToken = undefined
    },
    exclusive(work) {
      if (holdingLock) return Promise.reject(new Error('session.exclusive is not re-entrant.'))
      return locks.request(REFRESH_LOCK, async () => {
        holdingLock = true
        try {
          return await work()
        } finally {
          holdingLock = false
        }
      })
    },
    onInvalidated(listener) {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
    dispose() {
      channel?.removeEventListener('message', onMessage)
      channel?.close()
      listeners.clear()
      renewal?.abort()
    },
  }
}
