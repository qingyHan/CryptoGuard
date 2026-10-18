import { afterEach, describe, expect, it, vi } from 'vitest'

import { createSession, SessionChangedError } from '@/shared/lib/session'

type SessionOptions = Parameters<typeof createSession>[0]
type Session = ReturnType<typeof createSession>
type ChannelLike = NonNullable<SessionOptions['channel']>
type LocksLike = NonNullable<SessionOptions['locks']>
type ChannelListener = Parameters<ChannelLike['addEventListener']>[1]
interface Renewal {
  token: string
  subject: number | undefined
}
type Refresh = (signal: AbortSignal) => Promise<Renewal | null>

/** A renewal for the analyst the tests sign in as (userId 7), unless another subject is given. */
function renewed(token: string, subject: number | undefined = 7): Renewal {
  return { token, subject }
}

/**
 * An in-memory stand-in for BroadcastChannel('cg-session'): every channel opened on one bus is a tab.
 * Like the real thing, a message reaches every other open channel asynchronously, never the sender.
 */
function createBus() {
  const posted: unknown[] = []
  const members = new Set<{ listeners: Set<ChannelListener>; closed: boolean }>()

  function open(): ChannelLike & { isClosed(): boolean } {
    const member = { listeners: new Set<ChannelListener>(), closed: false }
    members.add(member)
    return {
      postMessage(message: unknown) {
        posted.push(message)
        for (const other of members) {
          if (other === member) continue
          const data: unknown = structuredClone(message)
          setTimeout(() => {
            if (other.closed) return
            for (const listener of other.listeners) listener({ data })
          }, 0)
        }
      },
      addEventListener(_type: 'message', listener: ChannelListener) {
        member.listeners.add(listener)
      },
      removeEventListener(_type: 'message', listener: ChannelListener) {
        member.listeners.delete(listener)
      },
      close() {
        member.closed = true
        members.delete(member)
      },
      isClosed: () => member.closed,
    }
  }

  return { posted, open }
}

/** A Web Locks stand-in that runs callbacks one at a time, like an exclusive lock shared by all tabs. */
function createSerialLocks(): LocksLike & { names: string[] } {
  const names: string[] = []
  let tail: Promise<unknown> = Promise.resolve()
  return {
    names,
    request<T>(name: string, work: () => Promise<T>): Promise<T> {
      names.push(name)
      const run = tail.then(work)
      tail = run.catch(() => undefined)
      return run
    },
  }
}

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void; reject: (reason: Error) => void } {
  let settleWith: ((value: T) => void) | undefined
  let failWith: ((reason: Error) => void) | undefined
  const promise = new Promise<T>((resolve, reject) => {
    settleWith = resolve
    failWith = reject
  })
  return { promise, resolve: (value) => settleWith?.(value), reject: (reason) => failWith?.(reason) }
}

/** Lets queued timers (bus deliveries) and promise continuations run. */
function settle(): Promise<void> {
  return new Promise<void>((resolve) => setTimeout(resolve, 0))
}

const opened: Session[] = []

function openSession(options: Partial<SessionOptions> & { refresh?: Refresh } = {}): Session {
  const session = createSession({
    refresh: vi.fn<Refresh>(async () => renewed('refreshed-token')),
    channel: null,
    locks: null,
    ...options,
  })
  opened.push(session)
  return session
}

/** A session wired the way production wires it: real BroadcastChannel and navigator.locks. */
function openDefaultSession(refresh: Refresh = async () => renewed('refreshed-token')): Session {
  const session = createSession({ refresh })
  opened.push(session)
  return session
}

afterEach(() => {
  for (const session of opened.splice(0)) session.dispose()
})

describe('session · token and identity in memory (behaviour 7)', () => {
  it('starts without a token', () => {
    const session = openSession()

    expect(session.token()).toBeUndefined()
  })

  it('keeps the token in memory and moves to a new revision on sign-in', () => {
    const session = openSession()
    const before = session.revision()

    session.signIn('access-1', 7, before)

    expect(session.token()).toBe('access-1')
    expect(session.revision()).toBe(before + 1)
  })

  it('never reads or writes browser storage', async () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem')
    const getItem = vi.spyOn(Storage.prototype, 'getItem')
    const removeItem = vi.spyOn(Storage.prototype, 'removeItem')
    const session = openSession()

    session.signIn('access-1', 7, session.revision())
    await session.refreshOnce()
    session.signOut()

    expect(setItem).not.toHaveBeenCalled()
    expect(getItem).not.toHaveBeenCalled()
    expect(removeItem).not.toHaveBeenCalled()
    expect(localStorage).toHaveLength(0)
    expect(sessionStorage).toHaveLength(0)
    expect(document.cookie).toBe('')
  })

  it('refuses a sign-in prepared for a revision that is no longer current, and writes nothing', () => {
    const session = openSession()
    const stale = session.revision()
    session.signIn('access-1', 7, stale)
    const current = session.revision()

    expect(() => session.signIn('late-token', 7, stale)).toThrow(SessionChangedError)
    expect(session.token()).toBe('access-1')
    expect(session.revision()).toBe(current)
  })
})

describe('session · single-flight renewal and cooldown (behaviour 8)', () => {
  it('shares one renewal between concurrent callers and stores the new token', async () => {
    const pending = deferred<Renewal | null>()
    const refresh = vi.fn<Refresh>(() => pending.promise)
    const session = openSession({ refresh })
    session.signIn('old-token', 7, session.revision())

    const first = session.refreshOnce()
    const second = session.refreshOnce()
    const third = session.refreshOnce()
    pending.resolve(renewed('new-token'))

    await expect(Promise.all([first, second, third])).resolves.toEqual([true, true, true])
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(refresh.mock.calls[0]?.[0]).toBeInstanceOf(AbortSignal)
    expect(session.token()).toBe('new-token')
  })

  it('starts a new renewal once the previous one has finished', async () => {
    const refresh = vi.fn<Refresh>(async () => renewed('new-token'))
    const session = openSession({ refresh })

    await expect(session.refreshOnce()).resolves.toBe(true)
    await expect(session.refreshOnce()).resolves.toBe(true)

    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('clears the token when renewal is refused', async () => {
    const refresh = vi.fn<Refresh>(async () => null)
    const session = openSession({ refresh })
    session.signIn('old-token', 7, session.revision())

    await expect(session.refreshOnce()).resolves.toBe(false)

    expect(session.token()).toBeUndefined()
  })

  it('after a network failure, answers false without a request for 30 seconds, then tries again', async () => {
    let clock = 1_000
    const refresh = vi.fn<Refresh>(async () => {
      throw new TypeError('Failed to fetch')
    })
    const session = openSession({ refresh, now: () => clock })

    await expect(session.refreshOnce()).resolves.toBe(false)
    expect(refresh).toHaveBeenCalledTimes(1)

    clock += 29_999
    await expect(session.refreshOnce()).resolves.toBe(false)
    expect(refresh).toHaveBeenCalledTimes(1)

    clock += 1
    await expect(session.refreshOnce()).resolves.toBe(false)
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('a successful renewal after the cooldown stores the token and leaves no cooldown behind', async () => {
    let clock = 0
    const refresh = vi.fn<Refresh>()
    refresh.mockRejectedValueOnce(new TypeError('Failed to fetch'))
    refresh.mockResolvedValueOnce(renewed('new-token'))
    refresh.mockResolvedValueOnce(renewed('newer-token'))
    const session = openSession({ refresh, now: () => clock })

    await session.refreshOnce()
    clock += 30_000
    await expect(session.refreshOnce()).resolves.toBe(true)
    await expect(session.refreshOnce()).resolves.toBe(true)

    expect(refresh).toHaveBeenCalledTimes(3)
    expect(session.token()).toBe('newer-token')
  })

  it('lifts the cooldown immediately on sign-in', async () => {
    const clock = 5_000
    const refresh = vi.fn<Refresh>()
    refresh.mockRejectedValueOnce(new TypeError('Failed to fetch'))
    refresh.mockResolvedValueOnce(renewed('new-token'))
    const session = openSession({ refresh, now: () => clock })

    await session.refreshOnce()
    session.signIn('signed-in-token', 7, session.revision())

    await expect(session.refreshOnce()).resolves.toBe(true)
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('honours a configured cooldown', async () => {
    let clock = 0
    const refresh = vi.fn<Refresh>(async () => {
      throw new TypeError('Failed to fetch')
    })
    const session = openSession({ refresh, now: () => clock, cooldownMs: 5_000 })

    await session.refreshOnce()
    clock += 4_999
    await session.refreshOnce()
    expect(refresh).toHaveBeenCalledTimes(1)

    clock += 1
    await session.refreshOnce()
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it.each([10, -1])('raises a configured cooldown of %i ms to the 1 second minimum', async (cooldownMs) => {
    let clock = 10_000
    const refresh = vi.fn<Refresh>(async () => {
      throw new TypeError('Failed to fetch')
    })
    const session = openSession({ refresh, now: () => clock, cooldownMs })

    await session.refreshOnce()
    clock += 999
    await session.refreshOnce()
    expect(refresh).toHaveBeenCalledTimes(1)

    clock += 1
    await session.refreshOnce()
    expect(refresh).toHaveBeenCalledTimes(2)
  })
})

/** A signed-in session whose renewal has started (refresh was called) and waits on `pending`. */
async function renewalStarted(): Promise<{
  session: Session
  pending: ReturnType<typeof deferred<Renewal | null>>
  renewal: Promise<boolean>
}> {
  const pending = deferred<Renewal | null>()
  const refresh = vi.fn<Refresh>(() => pending.promise)
  const session = openSession({ refresh })
  session.signIn('old-token', 7, session.revision())
  const renewal = session.refreshOnce()
  await vi.waitFor(() => expect(refresh).toHaveBeenCalledTimes(1))
  return { session, pending, renewal }
}

describe('session · stale renewals (behaviour 9)', () => {
  it('discards a renewal that returns after a new sign-in', async () => {
    const { session, pending, renewal } = await renewalStarted()

    session.signIn('new-token', 7, session.revision())
    pending.resolve(renewed('renewed-old-token'))
    await renewal

    expect(session.token()).toBe('new-token')
  })

  it('does not let a refused renewal clear a newer sign-in', async () => {
    const { session, pending, renewal } = await renewalStarted()

    session.signIn('new-token', 7, session.revision())
    pending.resolve(null)
    await renewal

    expect(session.token()).toBe('new-token')
  })

  it('does not let a failed renewal clear a newer sign-in', async () => {
    const { session, pending, renewal } = await renewalStarted()

    session.signIn('new-token', 7, session.revision())
    pending.reject(new TypeError('Failed to fetch'))
    await renewal

    expect(session.token()).toBe('new-token')
  })

  it('does not bring a signed-out session back to life', async () => {
    const { session, pending, renewal } = await renewalStarted()

    session.signOut()
    pending.resolve(renewed('renewed-old-token'))
    await renewal

    expect(session.token()).toBeUndefined()
  })

  it.each([
    ['signed in again', (session: Session) => session.signIn('new-token', 7, session.revision()), true, 'new-token'],
    ['signed out', (session: Session) => session.signOut(), false, undefined],
  ])(
    'does not call refresh when the tab %s before the renewal started, and reports whether it holds a token',
    async (_label, change, holdsToken, token) => {
      const refresh = vi.fn<Refresh>(async () => renewed('renewed-old-token'))
      const session = openSession({ refresh })
      session.signIn('old-token', 7, session.revision())

      const renewal = session.refreshOnce()
      change(session)

      await expect(renewal).resolves.toBe(holdsToken)
      expect(refresh).not.toHaveBeenCalled()
      expect(session.token()).toBe(token)
    },
  )
})

describe('session · renewal across tabs (behaviour 11)', () => {
  it('renews inside the cg-session-refresh lock, one tab at a time', async () => {
    const locks = createSerialLocks()
    const renewA = deferred<Renewal | null>()
    const renewB = deferred<Renewal | null>()
    const refreshA = vi.fn<Refresh>(() => renewA.promise)
    const refreshB = vi.fn<Refresh>(() => renewB.promise)
    const tabA = openSession({ refresh: refreshA, locks })
    const tabB = openSession({ refresh: refreshB, locks })

    const renewalA = tabA.refreshOnce()
    const renewalB = tabB.refreshOnce()
    await settle()

    expect(refreshA).toHaveBeenCalledTimes(1)
    expect(refreshB).not.toHaveBeenCalled()

    renewA.resolve(renewed('token-a'))
    await expect(renewalA).resolves.toBe(true)
    await settle()
    expect(refreshB).toHaveBeenCalledTimes(1)

    renewB.resolve(renewed('token-b'))
    await expect(renewalB).resolves.toBe(true)
    expect(locks.names).toEqual(['cg-session-refresh', 'cg-session-refresh'])
    expect(tabA.token()).toBe('token-a')
    expect(tabB.token()).toBe('token-b')
  })

  it('does not broadcast a renewal, so other tabs keep their own token', async () => {
    const bus = createBus()
    const onInvalidated = vi.fn<(reason: string) => void>()
    const tabA = openSession({ refresh: async () => renewed('token-a2'), channel: bus.open() })
    const tabB = openSession({ channel: bus.open() })
    tabB.signIn('token-b', 7, tabB.revision())
    await settle()
    bus.posted.length = 0
    const revisionB = tabB.revision()
    tabB.onInvalidated(onInvalidated)

    await tabA.refreshOnce()
    await settle()

    expect(bus.posted).toEqual([])
    expect(tabB.token()).toBe('token-b')
    expect(tabB.revision()).toBe(revisionB)
    expect(onInvalidated).not.toHaveBeenCalled()
  })

  it('still renews in a single flight when Web Locks are unavailable', async () => {
    const pending = deferred<Renewal | null>()
    const refresh = vi.fn<Refresh>(() => pending.promise)
    const session = openSession({ refresh, locks: null })

    const renewals = Promise.all([session.refreshOnce(), session.refreshOnce()])
    pending.resolve(renewed('new-token'))

    await expect(renewals).resolves.toEqual([true, true])
    expect(refresh).toHaveBeenCalledTimes(1)
  })
})

describe('session · broadcast between tabs (behaviour 12)', () => {
  it('announces a sign-in with its type only, never the token', () => {
    const bus = createBus()
    const session = openSession({ channel: bus.open() })

    session.signIn('secret-access-token', 7, session.revision())

    expect(bus.posted).toEqual([{ type: 'signed-in' }])
    expect(JSON.stringify(bus.posted)).not.toContain('secret-access-token')
  })

  it('announces a sign-out with its type only', () => {
    const bus = createBus()
    const session = openSession({ channel: bus.open() })
    session.signIn('secret-access-token', 7, session.revision())

    session.signOut()

    expect(bus.posted).toEqual([{ type: 'signed-in' }, { type: 'signed-out' }])
  })

  it('invalidates another tab as session-changed when this tab signs in', async () => {
    const bus = createBus()
    const tabA = openSession({ channel: bus.open() })
    const tabB = openSession({ channel: bus.open() })
    tabB.signIn('token-b', 7, tabB.revision())
    await settle()
    const revisionB = tabB.revision()
    const onInvalidated = vi.fn<(reason: string) => void>()
    tabB.onInvalidated(onInvalidated)

    tabA.signIn('token-a', 7, tabA.revision())
    await settle()

    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenCalledWith('session-changed')
    expect(tabB.token()).toBeUndefined()
    expect(tabB.revision()).toBe(revisionB + 1)
    expect(tabA.token()).toBe('token-a')
  })

  it('invalidates another tab as signed-out when this tab signs out', async () => {
    const bus = createBus()
    const tabA = openSession({ channel: bus.open() })
    const tabB = openSession({ channel: bus.open() })
    tabA.signIn('token-a', 7, tabA.revision())
    await settle()
    tabB.signIn('token-b', 7, tabB.revision())
    await settle()
    const onInvalidated = vi.fn<(reason: string) => void>()
    tabB.onInvalidated(onInvalidated)

    tabA.signOut()
    await settle()

    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenCalledWith('signed-out')
    expect(tabB.token()).toBeUndefined()
  })

  it('makes a sign-in prepared before an invalidation fail', async () => {
    const bus = createBus()
    const other = bus.open()
    const session = openSession({ channel: bus.open() })
    const prepared = session.revision()

    other.postMessage({ type: 'signed-in' })
    await settle()

    expect(() => session.signIn('late-token', 7, prepared)).toThrow(SessionChangedError)
    expect(session.token()).toBeUndefined()
  })

  it('invalidates only once until this tab signs in again', async () => {
    const bus = createBus()
    const other = bus.open()
    const session = openSession({ channel: bus.open() })
    session.signIn('token-b', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    other.postMessage({ type: 'signed-in' })
    other.postMessage({ type: 'signed-out' })
    other.postMessage({ type: 'signed-in' })
    await settle()
    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenLastCalledWith('session-changed')

    session.signIn('token-b2', 7, session.revision())
    other.postMessage({ type: 'signed-out' })
    await settle()
    expect(onInvalidated).toHaveBeenCalledTimes(2)
    expect(onInvalidated).toHaveBeenLastCalledWith('signed-out')
  })

  it('ignores messages that are not session announcements', async () => {
    const bus = createBus()
    const other = bus.open()
    const session = openSession({ channel: bus.open() })
    session.signIn('token-b', 7, session.revision())
    const revision = session.revision()
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    other.postMessage({ type: 'renewed' })
    other.postMessage('signed-in')
    other.postMessage(null)
    await settle()

    expect(onInvalidated).not.toHaveBeenCalled()
    expect(session.token()).toBe('token-b')
    expect(session.revision()).toBe(revision)
  })

  it('stops notifying a listener once it unsubscribes', async () => {
    const bus = createBus()
    const other = bus.open()
    const session = openSession({ channel: bus.open() })
    session.signIn('token-b', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    const unsubscribe = session.onInvalidated(onInvalidated)

    unsubscribe()
    other.postMessage({ type: 'signed-out' })
    await settle()

    expect(onInvalidated).not.toHaveBeenCalled()
    expect(session.token()).toBeUndefined()
  })

  it('closes its channel and stops reacting once disposed', async () => {
    const bus = createBus()
    const other = bus.open()
    const channel = bus.open()
    const session = createSession({ refresh: async () => null, channel, locks: null })
    session.signIn('token-b', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    session.dispose()
    other.postMessage({ type: 'signed-in' })
    await settle()

    expect(channel.isClosed()).toBe(true)
    expect(onInvalidated).not.toHaveBeenCalled()
  })
})

describe('session · sign-out (behaviour 12)', () => {
  it('completes locally: clears the token, moves to a new revision and announces it', () => {
    const bus = createBus()
    const refresh = vi.fn<Refresh>(async () => renewed('unused'))
    const session = openSession({ refresh, channel: bus.open() })
    session.signIn('token-a', 7, session.revision())
    const before = session.revision()

    session.signOut()

    expect(session.token()).toBeUndefined()
    expect(session.revision()).toBe(before + 1)
    expect(bus.posted).toEqual([{ type: 'signed-in' }, { type: 'signed-out' }])
    expect(refresh).not.toHaveBeenCalled()
  })

  it('signs out without a broadcast channel', () => {
    const session = openSession({ channel: null })
    session.signIn('token-a', 7, session.revision())

    session.signOut()

    expect(session.token()).toBeUndefined()
  })

  it('tells its own listeners that the session was signed out', () => {
    const session = openSession()
    session.signIn('token-a', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    session.signOut()

    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenCalledWith('signed-out')
  })

  it('keeps a newer sign-in when work prepared before the sign-out completes late', () => {
    const session = openSession()
    session.signIn('token-a', 7, session.revision())
    const beforeSignOut = session.revision()

    session.signOut()
    session.signIn('token-b', 7, session.revision())

    expect(() => session.signIn('token-a-late', 7, beforeSignOut)).toThrow(SessionChangedError)
    expect(session.token()).toBe('token-b')
  })
})

describe('session · default wiring', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('invalidates another tab through the real BroadcastChannel cg-session when none is given', async () => {
    const tabA = openDefaultSession()
    const tabB = openDefaultSession()
    tabB.signIn('token-b', 7, tabB.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    tabB.onInvalidated(onInvalidated)

    tabA.signOut()

    await vi.waitFor(() => expect(onInvalidated).toHaveBeenCalledWith('signed-out'))
    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(tabB.token()).toBeUndefined()
  })

  it('listens on the cg-session channel name', async () => {
    const outsider = new BroadcastChannel('cg-session')
    const session = openDefaultSession()
    session.signIn('token-a', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    outsider.postMessage({ type: 'signed-in' })

    await vi.waitFor(() => expect(onInvalidated).toHaveBeenCalledWith('session-changed'))
    outsider.close()
    expect(session.token()).toBeUndefined()
  })

  it('renews inside navigator.locks under cg-session-refresh when the browser has Web Locks', async () => {
    const locks = createSerialLocks()
    vi.stubGlobal('navigator', { locks })
    const refresh = vi.fn<Refresh>(async () => renewed('new-token'))
    const session = openDefaultSession(refresh)

    await expect(session.refreshOnce()).resolves.toBe(true)

    expect(locks.names).toEqual(['cg-session-refresh'])
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(session.token()).toBe('new-token')
  })

  it('falls back to a single flight in this tab when navigator.locks is missing', async () => {
    expect('locks' in navigator).toBe(false)
    const pending = deferred<Renewal | null>()
    const refresh = vi.fn<Refresh>(() => pending.promise)
    const session = openDefaultSession(refresh)

    const renewals = Promise.all([session.refreshOnce(), session.refreshOnce()])
    pending.resolve(renewed('new-token'))

    await expect(renewals).resolves.toEqual([true, true])
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(session.token()).toBe('new-token')
  })
})

describe('session · identity changes while waiting for the lock', () => {
  it('does not renew once the lock is free if the tab signed in meanwhile, and reports the token it holds', async () => {
    const locks = createSerialLocks()
    const holder = deferred<undefined>()
    const otherTab = locks.request('cg-session-refresh', () => holder.promise)
    const refresh = vi.fn<Refresh>(async () => renewed('renewed-token'))
    const session = openSession({ refresh, locks })
    session.signIn('old-token', 7, session.revision())

    const renewal = session.refreshOnce()
    await settle()
    session.signIn('new-token', 7, session.revision())
    holder.resolve(undefined)
    await otherTab

    await expect(renewal).resolves.toBe(true)
    expect(refresh).not.toHaveBeenCalled()
    expect(session.token()).toBe('new-token')
  })

  it('does not renew once the lock is free if the tab signed out meanwhile, and reports no token', async () => {
    const locks = createSerialLocks()
    const holder = deferred<undefined>()
    const otherTab = locks.request('cg-session-refresh', () => holder.promise)
    const refresh = vi.fn<Refresh>(async () => renewed('renewed-token'))
    const session = openSession({ refresh, locks })
    session.signIn('old-token', 7, session.revision())

    const renewal = session.refreshOnce()
    await settle()
    session.signOut()
    holder.resolve(undefined)
    await otherTab

    await expect(renewal).resolves.toBe(false)
    expect(refresh).not.toHaveBeenCalled()
    expect(session.token()).toBeUndefined()
  })
})

describe('session · refused renewals cool down too (behaviour 8)', () => {
  it('answers false without a request for 30 seconds after a refusal, then tries again', async () => {
    let clock = 1_000
    const refresh = vi.fn<Refresh>(async () => null)
    const session = openSession({ refresh, now: () => clock })
    session.signIn('old-token', 7, session.revision())

    await expect(session.refreshOnce()).resolves.toBe(false)
    expect(session.token()).toBeUndefined()

    clock += 29_999
    await expect(session.refreshOnce()).resolves.toBe(false)
    expect(refresh).toHaveBeenCalledTimes(1)

    clock += 1
    await session.refreshOnce()
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('clears the token when renewal fails', async () => {
    const refresh = vi.fn<Refresh>(async () => {
      throw new TypeError('Failed to fetch')
    })
    const session = openSession({ refresh })
    session.signIn('old-token', 7, session.revision())

    await expect(session.refreshOnce()).resolves.toBe(false)

    expect(session.token()).toBeUndefined()
  })

  it.each([
    ['sign-in', (session: Session) => session.signIn('signed-in-token', 7, session.revision())],
    ['sign-out', (session: Session) => session.signOut()],
  ])('lifts the cooldown immediately on %s', async (_label, change) => {
    const clock = 5_000
    const refresh = vi.fn<Refresh>()
    refresh.mockResolvedValueOnce(null)
    refresh.mockResolvedValueOnce(renewed('new-token'))
    const session = openSession({ refresh, now: () => clock })

    await session.refreshOnce()
    change(session)

    await expect(session.refreshOnce()).resolves.toBe(true)
    expect(refresh).toHaveBeenCalledTimes(2)
  })
})

/** A session whose renewal is in flight; the renewal rejects as soon as its signal is aborted. */
async function renewalInFlight(
  channel: ChannelLike | null = null,
): Promise<{ session: Session; signal: AbortSignal; pending: Promise<boolean> }> {
  const started = deferred<AbortSignal>()
  const session = openSession({
    channel,
    refresh: (signal) => {
      started.resolve(signal)
      return new Promise<Renewal | null>((_resolve, reject) => {
        signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')))
      })
    },
  })
  session.signIn('old-token', 7, session.revision())
  const pending = session.refreshOnce()
  const signal = await started.promise
  return { session, signal, pending }
}

describe('session · aborting a renewal in flight (behaviour 9)', () => {
  it('aborts the renewal request when the tab signs out', async () => {
    const { session, signal, pending } = await renewalInFlight()
    expect(signal.aborted).toBe(false)

    session.signOut()

    expect(signal.aborted).toBe(true)
    await pending
    expect(session.token()).toBeUndefined()
  })

  it('aborts the renewal request when the tab signs in', async () => {
    const { session, signal, pending } = await renewalInFlight()

    session.signIn('new-token', 7, session.revision())

    expect(signal.aborted).toBe(true)
    await pending
    expect(session.token()).toBe('new-token')
  })

  it('aborts the renewal request when another tab invalidates this one', async () => {
    const bus = createBus()
    const other = bus.open()
    const { session, signal, pending } = await renewalInFlight(bus.open())

    other.postMessage({ type: 'signed-in' })
    await vi.waitFor(() => expect(signal.aborted).toBe(true))

    await pending
    expect(session.token()).toBeUndefined()
  })
})

describe('session · identity check on renewal (behaviour 10)', () => {
  it('refuses a renewal for another user and invalidates the tab as session-changed', async () => {
    const session = openSession({ refresh: async () => renewed('someone-else-token', 8) })
    session.signIn('old-token', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    await expect(session.refreshOnce()).resolves.toBe(false)

    expect(session.token()).toBeUndefined()
    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenCalledWith('session-changed')
  })

  it.each([
    ['the same user', 7],
    ['no user', undefined],
  ])('accepts a renewal for %s', async (_label, subject) => {
    const session = openSession({ refresh: async () => renewed('renewed-token', subject) })
    session.signIn('old-token', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    await expect(session.refreshOnce()).resolves.toBe(true)

    expect(session.token()).toBe('renewed-token')
    expect(onInvalidated).not.toHaveBeenCalled()
  })

  it('accepts and remembers the identity on a cold start', async () => {
    const refresh = vi.fn<Refresh>()
    refresh.mockResolvedValueOnce(renewed('cold-token', 8))
    refresh.mockResolvedValueOnce(renewed('other-user-token', 9))
    const session = openSession({ refresh })
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    await expect(session.refreshOnce()).resolves.toBe(true)
    expect(session.token()).toBe('cold-token')

    await expect(session.refreshOnce()).resolves.toBe(false)
    expect(session.token()).toBeUndefined()
    expect(onInvalidated).toHaveBeenCalledWith('session-changed')
  })

  it('checks a renewal against the identity of the latest sign-in', async () => {
    const session = openSession({ refresh: async () => renewed('renewed-token', 7) })
    session.signIn('first-token', 8, session.revision())
    session.signIn('second-token', 7, session.revision())

    await expect(session.refreshOnce()).resolves.toBe(true)

    expect(session.token()).toBe('renewed-token')
  })
})

describe('session · exclusive work (behaviour 11)', () => {
  it('runs work inside the cg-session-refresh lock and returns its result', async () => {
    const locks = createSerialLocks()
    const session = openSession({ locks })

    await expect(session.exclusive(async () => 'signed-in')).resolves.toBe('signed-in')

    expect(locks.names).toEqual(['cg-session-refresh'])
  })

  it('does not start exclusive work while a renewal holds the lock', async () => {
    const locks = createSerialLocks()
    const renewal = deferred<Renewal | null>()
    const session = openSession({ locks, refresh: () => renewal.promise })
    let started = false

    const renewing = session.refreshOnce()
    await settle()
    const work = session.exclusive(async () => {
      started = true
      return 'done'
    })
    await settle()
    expect(started).toBe(false)

    renewal.resolve(renewed('renewed-token'))
    await renewing
    await expect(work).resolves.toBe('done')
    expect(started).toBe(true)
  })

  it('does not start a renewal while exclusive work holds the lock, in this tab or another', async () => {
    const locks = createSerialLocks()
    const refreshA = vi.fn<Refresh>(async () => renewed('token-a'))
    const refreshB = vi.fn<Refresh>(async () => renewed('token-b'))
    const tabA = openSession({ locks, refresh: refreshA })
    const tabB = openSession({ locks, refresh: refreshB })
    const gate = deferred<string>()

    const work = tabA.exclusive(() => gate.promise)
    const renewalA = tabA.refreshOnce()
    const renewalB = tabB.refreshOnce()
    await settle()
    expect(refreshA).not.toHaveBeenCalled()
    expect(refreshB).not.toHaveBeenCalled()

    gate.resolve('signed-in')
    await expect(work).resolves.toBe('signed-in')
    await Promise.all([renewalA, renewalB])
    expect(refreshA).toHaveBeenCalledTimes(1)
    expect(refreshB).toHaveBeenCalledTimes(1)
  })

  it('serialises exclusive work with renewal in this tab when Web Locks are unavailable', async () => {
    const renewal = deferred<Renewal | null>()
    const session = openSession({ locks: null, refresh: () => renewal.promise })
    let started = false

    const renewing = session.refreshOnce()
    const work = session.exclusive(async () => {
      started = true
      return 'done'
    })
    await settle()
    expect(started).toBe(false)

    renewal.resolve(renewed('renewed-token'))
    await renewing
    await expect(work).resolves.toBe('done')
  })

  it('passes a failure of the work on to the caller', async () => {
    const session = openSession({ locks: createSerialLocks() })

    await expect(
      session.exclusive(async () => {
        throw new Error('login failed')
      }),
    ).rejects.toThrow('login failed')
  })
})

describe('session · tabs without a session (behaviour 12)', () => {
  it.each(['signed-in', 'signed-out'])(
    'does not notify a tab that never had a session when another tab announces %s',
    async (type) => {
      const bus = createBus()
      const other = bus.open()
      const session = openSession({ channel: bus.open() })
      const before = session.revision()
      const onInvalidated = vi.fn<(reason: string) => void>()
      session.onInvalidated(onInvalidated)

      other.postMessage({ type })
      await settle()

      expect(onInvalidated).not.toHaveBeenCalled()
      expect(session.token()).toBeUndefined()
      expect(session.revision()).toBe(before + 1)
    },
  )

  it.each([
    ['signed-in', 'session-changed'],
    ['signed-out', 'signed-out'],
  ])('notifies a tab that had a session once when another tab announces %s', async (type, reason) => {
    const bus = createBus()
    const other = bus.open()
    const session = openSession({ channel: bus.open() })
    session.signIn('token-a', 7, session.revision())
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    other.postMessage({ type })
    other.postMessage({ type })
    await settle()

    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenCalledWith(reason)
  })

  it('counts an identity learnt from a cold-start renewal as a session', async () => {
    const bus = createBus()
    const other = bus.open()
    const session = openSession({ channel: bus.open(), refresh: async () => renewed('cold-token', 7) })
    await session.refreshOnce()
    const onInvalidated = vi.fn<(reason: string) => void>()
    session.onInvalidated(onInvalidated)

    other.postMessage({ type: 'signed-in' })
    await settle()

    expect(onInvalidated).toHaveBeenCalledTimes(1)
    expect(onInvalidated).toHaveBeenCalledWith('session-changed')
    expect(session.token()).toBeUndefined()
  })
})

describe('session · discarding a token the server refused (behaviour 5)', () => {
  it('clears the token when neither the revision nor the token has changed', () => {
    const session = openSession()
    session.signIn('refused-token', 7, session.revision())

    session.discard('refused-token', session.revision())

    expect(session.token()).toBeUndefined()
  })

  it('keeps a newer sign-in when the revision has changed', () => {
    const session = openSession()
    session.signIn('refused-token', 7, session.revision())
    const dispatched = session.revision()
    session.signIn('new-token', 7, session.revision())

    session.discard('refused-token', dispatched)

    expect(session.token()).toBe('new-token')
  })

  it('keeps a token renewed in the same session when the token has changed', async () => {
    const session = openSession({ refresh: async () => renewed('renewed-token') })
    session.signIn('refused-token', 7, session.revision())
    const revision = session.revision()
    await session.refreshOnce()

    session.discard('refused-token', revision)

    expect(session.token()).toBe('renewed-token')
  })
})

/** Resolves with 'timed out' after `ms`, to show that something else did not hang. */
function timeout(ms: number): Promise<'timed out'> {
  return new Promise((resolve) => setTimeout(() => resolve('timed out'), ms))
}

describe('session · exclusive work is not re-entrant (behaviour 11)', () => {
  it('answers a renewal asked for inside exclusive work with false at once, without calling refresh', async () => {
    const locks = createSerialLocks()
    const refresh = vi.fn<Refresh>(async () => renewed('renewed-token'))
    const session = openSession({ locks, refresh })
    session.signIn('old-token', 7, session.revision())

    const inside = await session.exclusive(async () => Promise.race([session.refreshOnce(), timeout(200)]))

    expect(inside).toBe(false)
    expect(refresh).not.toHaveBeenCalled()
    expect(session.token()).toBe('old-token')
  })

  it('refuses nested exclusive work', async () => {
    const session = openSession({ locks: createSerialLocks() })
    let nested: unknown

    await session.exclusive(async () => {
      nested = await Promise.race([
        session.exclusive(async () => 'nested').catch((error: unknown) => error),
        timeout(200),
      ])
    })

    expect(nested).toBeInstanceOf(Error)
    expect(nested instanceof Error ? nested.message : '').toContain('not re-entrant')
  })

  it('renews normally once the exclusive work has finished', async () => {
    const refresh = vi.fn<Refresh>(async () => renewed('renewed-token'))
    const session = openSession({ locks: createSerialLocks(), refresh })

    await session.exclusive(async () => 'done')

    await expect(session.refreshOnce()).resolves.toBe(true)
    expect(refresh).toHaveBeenCalledTimes(1)
  })

  it('renews normally after exclusive work that failed', async () => {
    const refresh = vi.fn<Refresh>(async () => renewed('renewed-token'))
    const session = openSession({ locks: createSerialLocks(), refresh })

    await expect(
      session.exclusive(async () => {
        throw new Error('login failed')
      }),
    ).rejects.toThrow('login failed')

    await expect(Promise.race([session.refreshOnce(), timeout(200)])).resolves.toBe(true)
    expect(refresh).toHaveBeenCalledTimes(1)
  })

  it('also refuses re-entry when Web Locks are unavailable', async () => {
    const refresh = vi.fn<Refresh>(async () => renewed('renewed-token'))
    const session = openSession({ locks: null, refresh })

    const inside = await session.exclusive(async () => Promise.race([session.refreshOnce(), timeout(200)]))

    expect(inside).toBe(false)
    expect(refresh).not.toHaveBeenCalled()
  })
})
