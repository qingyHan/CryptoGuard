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
 * - A page that was frozen or kept in the back/forward cache can miss those messages. Signing in or out
 *   therefore also leaves an opaque random marker in browser storage (never a token or a user), and a page
 *   shown again compares the marker with the last one it saw: a change ends its session once, as the
 *   message would have.
 * - A renewal that comes back for another user (another tab switched accounts and its message has not
 *   arrived yet) is not stored: the session reports `session-changed` instead.
 * - A response that arrives after the identity changed must not bring the old identity back: callers
 *   read `revision()` before a request and pass it on, and a renewal started under an older revision
 *   is discarded and aborted.
 */

export type InvalidationReason = 'session-changed' | 'signed-out'

/**
 * How a renewal ended: the tab holds a token (`renewed`); the backend refused the refresh cookie, or the
 * identity has ended here (`rejected`); or the backend could not be asked now: no answer, the cool-down
 * after one, or a sign-in holding the cookie (`unavailable`), which a later attempt may get past.
 */
type RenewalOutcome = 'renewed' | 'rejected' | 'unavailable'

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
  /** The same renewal as refreshOnce, saying why there is no token when there is none. */
  renew(): Promise<RenewalOutcome>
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

/** Where the sign-in/sign-out marker is kept; reads return null when there is none or storage is unavailable. */
interface MarkerStore {
  read(): string | null
  write(value: string): void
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
  /** Where to keep the marker (the composition root passes browser storage); absent or null, there is none. */
  marker?: MarkerStore | null
  /**
   * Subscribes to the page being shown again (back/forward cache, unfreezing, becoming visible) and
   * returns an unsubscribe function. Defaults to pageshow, resume and visibilitychange; null disables it.
   */
  onResume?: ((listener: () => void) => () => void) | null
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

function defaultOnResume(listener: () => void): () => void {
  const onPageShow = (event: PageTransitionEvent): void => {
    if (event.persisted) listener()
  }
  const onVisibility = (): void => {
    if (document.visibilityState === 'visible') listener()
  }
  window.addEventListener('pageshow', onPageShow)
  document.addEventListener('resume', listener)
  document.addEventListener('visibilitychange', onVisibility)
  return () => {
    window.removeEventListener('pageshow', onPageShow)
    document.removeEventListener('resume', listener)
    document.removeEventListener('visibilitychange', onVisibility)
  }
}

/** A marker no other tab can have written: the announcement type and 128 random bits. */
function newMarker(type: Message['type']): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  return `${type}:${Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('')}`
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
  const marker = options.marker ?? null
  const onResume =
    options.onResume === undefined ? (typeof window === 'undefined' ? null : defaultOnResume) : options.onResume

  let accessToken: string | undefined
  let subject: number | undefined
  let revision = 0
  let coolingUntil = 0
  /** What the renewal that started the cool-down came to. */
  let cooledAfter: Exclude<RenewalOutcome, 'renewed'> = 'unavailable'
  let inFlight: Promise<RenewalOutcome> | undefined
  let renewal: AbortController | undefined
  let invalidated = false
  /** Whether this tab is running `exclusive` work, which holds the refresh lock. */
  let holdingLock = false
  const listeners = new Set<(reason: InvalidationReason) => void>()
  /** The last marker this tab wrote or caught up with. */
  let seenMarker = marker?.read() ?? null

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

  /** Another tab signed in or out: drop this tab's identity. */
  const follow = (type: Message['type']): void => {
    const hadSession = accessToken !== undefined || subject !== undefined
    forget()
    // A tab that had no session (the sign-in page, say) has nothing to clear or report.
    if (hadSession) invalidate(type === 'signed-in' ? 'session-changed' : 'signed-out')
  }

  const onMessage = (event: { data: unknown }): void => {
    if (!isMessage(event.data)) return
    // The marker was written with the message, so the resume check has nothing left to catch up on.
    seenMarker = marker?.read() ?? seenMarker
    follow(event.data.type)
  }
  channel?.addEventListener('message', onMessage)

  /** Catches up with a sign-in or sign-out whose message this page missed while it was not running. */
  const onResumed = (): void => {
    if (marker === null) return
    const current = marker.read()
    if (current === seenMarker) return
    seenMarker = current
    // A cleared marker means storage was wiped; the session cannot be vouched for either.
    follow(current?.startsWith('signed-out:') === true ? 'signed-out' : 'signed-in')
  }
  const stopResume = onResume?.(onResumed)

  // BroadcastChannel.postMessage takes no target origin (that is window.postMessage), so the lint rule
  // asking for one is off for this module in .oxlintrc.json.
  const broadcast = (message: Message): void => {
    // The marker first: a tab that hears the message and then reads the marker finds the new one, and
    // does not follow the same change again when it is next shown.
    if (marker !== null) {
      seenMarker = newMarker(message.type)
      marker.write(seenMarker)
    }
    channel?.postMessage(message)
  }

  /** After the identity changed under a renewal, what the tab holds now is the answer. */
  const held = (): RenewalOutcome => (accessToken === undefined ? 'rejected' : 'renewed')

  const coolDown = (outcome: Exclude<RenewalOutcome, 'renewed'>): RenewalOutcome => {
    accessToken = undefined
    coolingUntil = now() + cooldownMs
    cooledAfter = outcome
    return outcome
  }

  const runRenewal = async (): Promise<RenewalOutcome> => {
    const startedAt = revision
    const controller = new AbortController()
    renewal = controller
    const attempt = async (): Promise<RenewalOutcome> => {
      if (revision !== startedAt) return held()
      if (now() < coolingUntil) return cooledAfter
      try {
        const renewed = await options.refresh(controller.signal)
        if (revision !== startedAt) return held()
        if (renewed === null) return coolDown('rejected')
        if (subject !== undefined && renewed.subject !== undefined && renewed.subject !== subject) {
          forget()
          invalidate('session-changed')
          return 'rejected'
        }
        accessToken = renewed.token
        subject = renewed.subject ?? subject
        coolingUntil = 0
        return 'renewed'
      } catch {
        if (revision !== startedAt) return held()
        return coolDown('unavailable')
      }
    }
    return locks.request(REFRESH_LOCK, attempt)
  }

  const renewOnce = (): Promise<RenewalOutcome> => {
    // Waiting for the lock this tab already holds would never end; during a sign-in there is nothing
    // to renew anyway, since the identity is about to change.
    if (holdingLock) return Promise.resolve('unavailable')
    if (inFlight !== undefined) return inFlight
    if (now() < coolingUntil) return Promise.resolve(cooledAfter)
    const current = runRenewal().finally(() => {
      if (inFlight === current) inFlight = undefined
    })
    inFlight = current
    return current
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
    async refreshOnce() {
      return (await renewOnce()) === 'renewed'
    },
    renew: renewOnce,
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
      stopResume?.()
      listeners.clear()
      renewal?.abort()
    },
  }
}
