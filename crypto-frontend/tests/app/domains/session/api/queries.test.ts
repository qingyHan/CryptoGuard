import { MutationObserver, QueryClient } from '@tanstack/react-query'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { createPlatform, type PlatformOptions } from '@/app/platform'
import { ApiError, createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'

import { LoginFailure } from '@/domains/session/model'
import { sessionMutations, sessionQueries } from '@/domains/session/api/queries'

type ChannelLike = NonNullable<PlatformOptions['channel']>
type ChannelListener = Parameters<ChannelLike['addEventListener']>[1]

/** An in-memory BroadcastChannel bus: each opened end is a tab; messages reach the other tabs asynchronously. */
function createBus(): { open: () => ChannelLike } {
  const members = new Set<Set<ChannelListener>>()
  return {
    open() {
      const listeners = new Set<ChannelListener>()
      members.add(listeners)
      return {
        postMessage(message: unknown) {
          for (const other of members) {
            if (other === listeners) continue
            const data: unknown = structuredClone(message)
            setTimeout(() => {
              for (const listener of other) listener({ data })
            }, 0)
          }
        },
        addEventListener(_type: 'message', listener: ChannelListener) {
          listeners.add(listener)
        },
        removeEventListener(_type: 'message', listener: ChannelListener) {
          listeners.delete(listener)
        },
        close() {
          members.delete(listeners)
        },
      }
    },
  }
}

function queryClient(): QueryClient {
  return new QueryClient()
}

function deferred(): { promise: Promise<void>; resolve: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, resolve: () => open?.() }
}

async function failure(promise: Promise<unknown>): Promise<LoginFailure> {
  try {
    await promise
  } catch (error) {
    if (error instanceof LoginFailure) return error
    throw error
  }
  throw new Error('expected the login to fail')
}

function signIn(platform: ReturnType<typeof createPlatform>, client: QueryClient): Promise<unknown> {
  const observer = new MutationObserver(client, sessionMutations.login(platform))
  return observer.mutate({ username: 'analyst', password: 's3cret' })
}

describe('sessionMutations.login (behaviour 16)', () => {
  it('signs the tab in with the new token and resolves with the profile', async () => {
    server.use(http.post('/api/auth/login', () => respondWith('auth/login.ok')))
    const client = queryClient()
    const platform = createPlatform(client, { channel: null, locks: null })

    const profile = await signIn(platform, client)

    expect(profile).toEqual({
      userId: 7,
      tenantId: 1,
      username: 'analyst',
      displayName: '值守分析员',
      roles: ['ROLE_USER'],
    })
    expect(platform.session.token()).toBe('access-token-for-analyst')
  })

  it('fails as rejected on wrong credentials and stays signed out', async () => {
    server.use(http.post('/api/auth/login', () => respondWith('auth/login.rejected')))
    const client = queryClient()
    const platform = createPlatform(client, { channel: null, locks: null })

    const error = await failure(signIn(platform, client))

    expect(error.kind).toBe('rejected')
    expect(platform.session.token()).toBeUndefined()
  })

  it.each([
    [
      'signs in',
      (other: ReturnType<typeof createPlatform>) => other.session.signIn('other-token', 9, other.session.revision()),
    ],
    ['signs out', (other: ReturnType<typeof createPlatform>) => other.session.signOut()],
  ])('fails as session-changed without writing the token when another tab %s mid-login', async (_label, change) => {
    const gate = deferred()
    let received = false
    server.use(
      http.post('/api/auth/login', async () => {
        received = true
        await gate.promise
        return respondWith('auth/login.ok')
      }),
    )
    const bus = createBus()
    const clientA = queryClient()
    const tabA = createPlatform(clientA, { channel: bus.open(), locks: null })
    const tabB = createPlatform(queryClient(), { channel: bus.open(), locks: null })

    const pending = signIn(tabA, clientA)
    await vi.waitFor(() => expect(received).toBe(true))
    change(tabB)
    await new Promise<void>((resolve) => setTimeout(resolve, 10))
    gate.resolve()
    const error = await failure(pending)

    expect(error.kind).toBe('session-changed')
    expect(tabA.session.token()).toBeUndefined()
    tabA.session.dispose()
    tabB.session.dispose()
  })
})

/** Runs the renewal query once against MSW, as the session's refresh function does. */
function renew(): Promise<unknown> {
  const session = createSession({ refresh: async () => null, channel: null, locks: null })
  const httpClient = createHttpClient({ session })
  return queryClient().query(sessionQueries.renewal(httpClient))
}

describe('sessionQueries.renewal (behaviours 5 and 8)', () => {
  it('resolves with the new token and the user id as subject', async () => {
    server.use(http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')))

    await expect(renew()).resolves.toEqual({ token: 'refreshed-token-for-analyst', subject: 7 })
  })

  it('resolves with no subject when the renewal carries no user', async () => {
    server.use(
      http.post('/api/auth/refresh', () =>
        HttpResponse.json({ code: 200, message: 'Success', data: { accessToken: 'renewed-token' } }),
      ),
    )

    const renewal = await renew()

    expect(renewal).toEqual({ token: 'renewed-token', subject: undefined })
  })

  it.each([
    ['401 already rotated', 401, 'Refresh token already rotated'],
    ['401 rejected', 401, '认证失败，请重新登录'],
    ['400 refreshToken is required', 400, 'refreshToken is required'],
    ['403', 403, 'Forbidden'],
  ])('treats %s as a refusal and resolves with null', async (_label, status, message) => {
    server.use(http.post('/api/auth/refresh', () => HttpResponse.json({ code: status, message }, { status })))

    await expect(renew()).resolves.toBeNull()
  })

  it.each([
    ['429', 429, 'rate-limited'],
    ['500', 500, 'server'],
    ['503', 503, 'server'],
  ] as const)('throws on %s instead of treating it as a refusal', async (_label, status, kind) => {
    server.use(http.post('/api/auth/refresh', () => HttpResponse.json({ code: status, message: 'failed' }, { status })))

    const error: unknown = await renew().catch((thrown: unknown) => thrown)

    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({ kind })
  })

  it('throws when the network fails', async () => {
    server.use(http.post('/api/auth/refresh', () => HttpResponse.error()))

    const error: unknown = await renew().catch((thrown: unknown) => thrown)

    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({ kind: 'network' })
  })
})

describe('sessionQueries.renewal · profile', () => {
  it('caches the user the renewal names, so the shell needs no /auth/me', async () => {
    server.use(http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')))
    const client = queryClient()
    const session = createSession({ refresh: async () => null, channel: null, locks: null })
    const platform = createPlatform(client, { channel: null, locks: null })

    await client.query(sessionQueries.renewal(createHttpClient({ session })))

    expect(client.getQueryData(sessionQueries.me(platform).queryKey)).toEqual({
      userId: 7,
      tenantId: 1,
      username: 'analyst',
      displayName: '值守分析员',
      roles: ['ROLE_USER'],
    })
  })
})

describe('sessionQueries.me', () => {
  it('reads the signed-in user from /auth/me with the access token', async () => {
    const authorization: (string | null)[] = []
    server.use(
      http.post('/api/auth/login', () => respondWith('auth/login.ok')),
      http.get('/api/auth/me', ({ request }) => {
        authorization.push(request.headers.get('Authorization'))
        return respondWith('auth/me.ok')
      }),
    )
    const client = queryClient()
    const platform = createPlatform(client, { channel: null, locks: null })
    await signIn(platform, client)
    client.removeQueries({ queryKey: sessionQueries.me(platform).queryKey })

    const profile = await client.query(sessionQueries.me(platform))

    expect(profile.displayName).toBe('值守分析员')
    expect(authorization).toEqual(['Bearer access-token-for-analyst'])
  })

  it('keeps the profile for the life of the page and does not retry a failure on its own', () => {
    const platform = createPlatform(queryClient(), { channel: null, locks: null })
    const options = sessionQueries.me(platform)

    expect(options.staleTime).toBe(Number.POSITIVE_INFINITY)
    expect(options.retry).toBe(false)
  })
})

function signOut(platform: ReturnType<typeof createPlatform>, client: QueryClient): Promise<unknown> {
  return new MutationObserver(client, sessionMutations.logout(platform)).mutate()
}

describe('sessionMutations.logout', () => {
  it('signs out at the backend with the token, then here, reporting signed-out', async () => {
    const authorization: (string | null)[] = []
    server.use(
      http.post('/api/auth/login', () => respondWith('auth/login.ok')),
      http.post('/api/auth/logout', ({ request }) => {
        authorization.push(request.headers.get('Authorization'))
        return respondWith('auth/logout.ok')
      }),
    )
    const client = queryClient()
    const platform = createPlatform(client, { channel: null, locks: null })
    await signIn(platform, client)
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    await signOut(platform, client)

    expect(authorization).toEqual(['Bearer access-token-for-analyst'])
    expect(platform.session.token()).toBeUndefined()
    expect(ended).toHaveBeenCalledExactlyOnceWith('signed-out')
  })

  it('still signs out here when the backend fails, and reports the failure', async () => {
    server.use(
      http.post('/api/auth/login', () => respondWith('auth/login.ok')),
      http.post('/api/auth/logout', () => respondWith('auth/logout.failed')),
    )
    const client = queryClient()
    const platform = createPlatform(client, { channel: null, locks: null })
    await signIn(platform, client)
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    const error: unknown = await signOut(platform, client).catch((thrown: unknown) => thrown)

    expect(error).toBeInstanceOf(ApiError)
    expect(platform.session.token()).toBeUndefined()
    expect(ended).toHaveBeenCalledExactlyOnceWith('signed-out')
  })

  it('holds the refresh lock while it runs, so no renewal rotates the cookie being revoked', async () => {
    const gate = deferred()
    let received = false
    server.use(
      http.post('/api/auth/login', () => respondWith('auth/login.ok')),
      http.post('/api/auth/logout', async () => {
        received = true
        await gate.promise
        return respondWith('auth/logout.ok')
      }),
    )
    const client = queryClient()
    const platform = createPlatform(client, { channel: null, locks: null })
    await signIn(platform, client)

    const pending = signOut(platform, client)
    await vi.waitFor(() => expect(received).toBe(true))
    // A renewal attempted meanwhile does not wait for the lock the sign-out holds; it reports no token.
    await expect(platform.session.refreshOnce()).resolves.toBe(false)
    gate.resolve()
    await pending
  })
})
