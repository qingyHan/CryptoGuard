import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'

import { ApiError, createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'

import { register, toRegisterFailure } from '@/domains/account/api/account-api'

function client() {
  return createHttpClient({ session: createSession({ refresh: async () => null, channel: null, locks: null }) })
}

const ACCOUNT = { username: 'analyst', password: 'secret1', email: '' }

describe('register', () => {
  it('posts the account without a token and returns the created username', async () => {
    let authorization: string | null = 'unset'
    server.use(
      http.post('/api/auth/register', ({ request }) => {
        authorization = request.headers.get('Authorization')
        return respondWith('auth/me.ok')
      }),
    )

    await expect(register(client(), ACCOUNT)).resolves.toBe('analyst')
    expect(authorization).toBeNull()
  })

  it('treats a response without a username as a contract failure', async () => {
    server.use(http.post('/api/auth/register', () => HttpResponse.json({ code: 200, message: 'ok', data: {} })))

    const error: unknown = await register(client(), ACCOUNT).catch((caught: unknown) => caught)

    expect(error).toBeInstanceOf(ApiError)
    expect(toRegisterFailure(error).kind).toBe('malformed')
  })
})

/** The registration failure for a response with `status` and the backend's `message`. */
const failureOf = (status: number, message = ''): ReturnType<typeof toRegisterFailure> =>
  toRegisterFailure(
    new ApiError({
      kind: status === 400 ? 'business' : status === 429 ? 'rate-limited' : 'server',
      endpoint: 'POST /auth/register',
      message: 'diagnostics',
      status,
      serverMessage: message,
      traceId: 'trace-1',
    }),
  )

describe('toRegisterFailure', () => {
  it('keeps the backend reason for a refused registration and the trace id for its own failures', () => {
    expect(failureOf(400, '用户名已存在')).toMatchObject({ kind: 'rejected', message: '用户名已存在' })
    expect(failureOf(429).kind).toBe('throttled')
    expect(failureOf(503)).toMatchObject({ kind: 'unavailable', traceId: 'trace-1' })
  })

  it('drops the field name the backend puts before a validation message, and shows no backend text for other failures', () => {
    expect(failureOf(400, 'username: 用户名长度必须在3-20位之间').message).toBe('用户名长度必须在3-20位之间')
    expect(failureOf(503, 'Request method POST not supported').message).toBe('')
    expect(
      toRegisterFailure(
        new ApiError({
          kind: 'forbidden',
          endpoint: 'POST /auth/register',
          message: 'diagnostics',
          status: 403,
          serverMessage: 'Content-Type application/xml not supported',
          traceId: 'trace-2',
        }),
      ),
    ).toMatchObject({ kind: 'other', message: '', traceId: 'trace-2' })
  })

  it('turns anything that is not a request failure into a generic one', () => {
    expect(toRegisterFailure(new Error('boom'))).toMatchObject({ kind: 'other', message: '' })
  })
})
