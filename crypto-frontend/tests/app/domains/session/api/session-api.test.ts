import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { ApiError, createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'

import { login, refresh } from '@/domains/session/api/session-api'

const ANALYST_WITHOUT_ID = {
  tenantId: 1,
  username: 'analyst',
  displayName: '值守分析员',
  roles: ['ROLE_USER'],
}

const ANALYST = { userId: 7, ...ANALYST_WITHOUT_ID }

function setup() {
  const renew = vi.fn<(signal: AbortSignal) => Promise<{ token: string; subject: number | undefined } | null>>(
    async () => null,
  )
  const session = createSession({ refresh: renew, channel: null, locks: null })
  const client = createHttpClient({ session })
  return { client, session, renew }
}

function envelope(data: unknown, traceId = 'trace-sample'): HttpResponse<string> {
  return new HttpResponse(JSON.stringify({ code: 200, message: 'Success', data, traceId }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function rejection(promise: Promise<unknown>): Promise<ApiError> {
  try {
    await promise
  } catch (error) {
    if (error instanceof ApiError) return error
    throw error
  }
  throw new Error('expected the call to be rejected')
}

/** What the handler saw of the request, for assertions after the call. */
interface Seen {
  authorization: string | null
  body: unknown
}

function capture(): { seen: Seen[]; record: (request: Request) => Promise<void> } {
  const seen: Seen[] = []
  return {
    seen,
    async record(request) {
      const text = await request.text()
      const body: unknown = text === '' ? undefined : JSON.parse(text)
      seen.push({ authorization: request.headers.get('Authorization'), body })
    },
  }
}

describe('login', () => {
  it('posts the credentials without a bearer token and maps the response', async () => {
    const { client, session } = setup()
    session.signIn('previous-token', 7, session.revision())
    const { seen, record } = capture()
    server.use(
      http.post('/api/auth/login', async ({ request }) => {
        await record(request)
        return respondWith('auth/login.ok')
      }),
    )

    const result = await login(client, { username: 'analyst', password: 's3cret' })

    expect(result).toEqual({ accessToken: 'access-token-for-analyst', user: ANALYST })
    expect(seen).toEqual([{ authorization: null, body: { username: 'analyst', password: 's3cret' } }])
  })

  it('rejects wrong credentials as unauthorized without trying to renew', async () => {
    const { client, renew } = setup()
    server.use(http.post('/api/auth/login', () => respondWith('auth/login.rejected')))

    const error = await rejection(login(client, { username: 'analyst', password: 'wrong' }))

    expect(error).toMatchObject({
      kind: 'unauthorized',
      status: 401,
      traceId: 'trace-login-401',
      endpoint: 'POST /auth/login',
    })
    expect(renew).not.toHaveBeenCalled()
  })

  it('rejects an empty access token as a contract error', async () => {
    const { client } = setup()
    server.use(http.post('/api/auth/login', () => envelope({ accessToken: '', user: ANALYST }, 'trace-empty-token')))

    const error = await rejection(login(client, { username: 'analyst', password: 's3cret' }))

    expect(error).toMatchObject({ kind: 'contract', traceId: 'trace-empty-token', endpoint: 'POST /auth/login' })
  })

  it('rejects a missing access token as a contract error', async () => {
    const { client } = setup()
    server.use(http.post('/api/auth/login', () => envelope({ user: ANALYST })))

    const error = await rejection(login(client, { username: 'analyst', password: 's3cret' }))

    expect(error).toMatchObject({ kind: 'contract', endpoint: 'POST /auth/login' })
  })

  it('rejects a user without userId as a contract error [A-S7-05]', async () => {
    const { client } = setup()
    server.use(http.post('/api/auth/login', () => envelope({ accessToken: 'token', user: ANALYST_WITHOUT_ID })))

    const error = await rejection(login(client, { username: 'analyst', password: 's3cret' }))

    expect(error).toMatchObject({ kind: 'contract', endpoint: 'POST /auth/login' })
  })

  it('rejects a userId that is not a number as a contract error', async () => {
    const { client } = setup()
    server.use(
      http.post('/api/auth/login', () => envelope({ accessToken: 'token', user: { ...ANALYST, userId: '7' } })),
    )

    const error = await rejection(login(client, { username: 'analyst', password: 's3cret' }))

    expect(error).toMatchObject({ kind: 'contract', endpoint: 'POST /auth/login' })
  })

  it('falls back to the username when displayName is missing, and to no roles when roles are missing', async () => {
    const { client } = setup()
    server.use(
      http.post('/api/auth/login', () =>
        envelope({ accessToken: 'token', user: { userId: 9, tenantId: 2, username: 'ops' } }),
      ),
    )

    const result = await login(client, { username: 'ops', password: 's3cret' })

    expect(result.user).toEqual({ userId: 9, tenantId: 2, username: 'ops', displayName: 'ops', roles: [] })
  })

  it('normalises roles to upper case with the ROLE_ prefix', async () => {
    const { client } = setup()
    server.use(
      http.post('/api/auth/login', () =>
        envelope({ accessToken: 'token', user: { ...ANALYST, roles: ['admin', 'ROLE_OPS', 'role_user', 'Analyst'] } }),
      ),
    )

    const result = await login(client, { username: 'analyst', password: 's3cret' })

    expect(result.user.roles).toEqual(['ROLE_ADMIN', 'ROLE_OPS', 'ROLE_USER', 'ROLE_ANALYST'])
  })

  it('trims, upper-cases, prefixes and de-duplicates roles', async () => {
    const { client } = setup()
    server.use(
      http.post('/api/auth/login', () =>
        envelope({
          accessToken: 'token',
          user: { ...ANALYST, roles: [' admin ', 'ROLE_ADMIN', 'ops', ' role_user ', 'OPS'] },
        }),
      ),
    )

    const result = await login(client, { username: 'analyst', password: 's3cret' })

    expect(result.user.roles).toEqual(['ROLE_ADMIN', 'ROLE_OPS', 'ROLE_USER'])
  })

  it('keeps a tenant id of null', async () => {
    const { client } = setup()
    server.use(
      http.post('/api/auth/login', () => envelope({ accessToken: 'token', user: { ...ANALYST, tenantId: null } })),
    )

    const result = await login(client, { username: 'analyst', password: 's3cret' })

    expect(result.user.tenantId).toBeNull()
  })
})

describe('refresh', () => {
  it('posts without a bearer token and maps the renewed token and user', async () => {
    const { client, session } = setup()
    session.signIn('expired-token', 7, session.revision())
    const { seen, record } = capture()
    server.use(
      http.post('/api/auth/refresh', async ({ request }) => {
        await record(request)
        return respondWith('auth/refresh.ok')
      }),
    )

    const result = await refresh(client, new AbortController().signal)

    expect(result).toEqual({ accessToken: 'refreshed-token-for-analyst', user: ANALYST })
    expect(seen).toHaveLength(1)
    expect(seen[0]?.authorization).toBeNull()
  })

  it.each([
    ['without a user field', { accessToken: 'renewed-token' }],
    ['with user: null', { accessToken: 'renewed-token', user: null }],
  ])('accepts a renewal %s, with no user', async (_label, data) => {
    const { client } = setup()
    server.use(http.post('/api/auth/refresh', () => envelope(data)))

    const result = await refresh(client, new AbortController().signal)

    expect(result.accessToken).toBe('renewed-token')
    expect(result.user).toBeUndefined()
  })

  it('rejects an empty access token without a user as a contract error', async () => {
    const { client } = setup()
    server.use(http.post('/api/auth/refresh', () => envelope({ accessToken: '' }, 'trace-refresh-empty')))

    const error = await rejection(refresh(client, new AbortController().signal))

    expect(error).toMatchObject({ kind: 'contract', traceId: 'trace-refresh-empty', endpoint: 'POST /auth/refresh' })
  })

  it('rejects a refused renewal as unauthorized without renewing again', async () => {
    const { client, session, renew } = setup()
    session.signIn('expired-token', 7, session.revision())
    server.use(http.post('/api/auth/refresh', () => respondWith('auth/refresh.rejected')))

    const error = await rejection(refresh(client, new AbortController().signal))

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401, endpoint: 'POST /auth/refresh' })
    expect(renew).not.toHaveBeenCalled()
  })

  it('rejects an empty access token as a contract error', async () => {
    const { client } = setup()
    server.use(http.post('/api/auth/refresh', () => envelope({ accessToken: '', user: ANALYST })))

    const error = await rejection(refresh(client, new AbortController().signal))

    expect(error).toMatchObject({ kind: 'contract', endpoint: 'POST /auth/refresh' })
  })

  it('rejects a user without userId as a contract error', async () => {
    const { client } = setup()
    server.use(http.post('/api/auth/refresh', () => envelope({ accessToken: 'token', user: ANALYST_WITHOUT_ID })))

    const error = await rejection(refresh(client, new AbortController().signal))

    expect(error).toMatchObject({ kind: 'contract', endpoint: 'POST /auth/refresh' })
  })

  it('rejects as aborted when its signal is aborted', async () => {
    const { client } = setup()
    const controller = new AbortController()
    server.use(
      http.post('/api/auth/refresh', async () => {
        controller.abort()
        await new Promise<void>((resolve) => setTimeout(resolve, 20))
        return respondWith('auth/refresh.ok')
      }),
    )

    const error = await rejection(refresh(client, controller.signal))

    expect(error).toMatchObject({ kind: 'aborted', endpoint: 'POST /auth/refresh' })
  })
})
