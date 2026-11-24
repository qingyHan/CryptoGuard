import { screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import { ApiError, createHttpClient, endpoint } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'

/** What the client handed to fetch for one request. */
interface Sent {
  url: string
  method: string | undefined
  headers: Headers
  credentials: RequestCredentials | undefined
  body: unknown
  signal: AbortSignal | undefined
}

type Responder = (sent: Sent, index: number) => Response | Promise<Response>

function urlOf(input: RequestInfo | URL): string {
  if (typeof input === 'string') return input
  if (input instanceof URL) return input.href
  return input.url
}

/** A fetch stand-in that records every call and answers through `responder`. */
function fakeFetch(responder: Responder): { fetch: typeof fetch; sent: Sent[] } {
  const sent: Sent[] = []
  const fetchImpl: typeof fetch = async (input, init) => {
    const rawBody = init?.body
    const record: Sent = {
      url: urlOf(input),
      method: init?.method,
      headers: new Headers(init?.headers),
      credentials: init?.credentials,
      body: typeof rawBody === 'string' ? JSON.parse(rawBody) : rawBody,
      signal: init?.signal ?? undefined,
    }
    sent.push(record)
    return responder(record, sent.length - 1)
  }
  return { fetch: fetchImpl, sent }
}

function json(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
}

function ok(data: unknown): Response {
  return json({ code: 200, message: 'Success', data, timestamp: '2026-10-18T02:00:00Z' })
}

/** Rejects like a real fetch when its signal is aborted, and never answers otherwise. */
function hang(sent: Sent): Promise<Response> {
  return new Promise<Response>((_resolve, reject) => {
    const signal = sent.signal
    signal?.addEventListener('abort', () => {
      const reason: unknown = signal.reason
      reject(reason)
    })
  })
}

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void } {
  let settleWith: ((value: T) => void) | undefined
  const promise = new Promise<T>((resolve) => {
    settleWith = resolve
  })
  return { promise, resolve: (value) => settleWith?.(value) }
}

async function rejection(promise: Promise<unknown>): Promise<ApiError> {
  try {
    await promise
  } catch (error) {
    if (error instanceof ApiError) return error
    throw error
  }
  throw new Error('expected the request to be rejected')
}

const identity = (data: unknown): unknown => data

type Refresh = (signal: AbortSignal) => Promise<{ token: string; subject: number | undefined } | null>

function setup(responder: Responder, options: { timeoutMs?: number; baseUrl?: string; now?: () => number } = {}) {
  const refresh = vi.fn<Refresh>(async () => ({ token: 'fresh-token', subject: 7 }))
  const session = createSession({ refresh, channel: null, locks: null })
  const fake = fakeFetch(responder)
  const client = createHttpClient({ session, fetch: fake.fetch, ...options })
  return { client, session, refresh, sent: fake.sent }
}

const getThing = endpoint('GET', '/things')
const getThingById = endpoint('GET', '/things/{id}')
const postThing = endpoint('POST', '/things')
const publicPost = endpoint('POST', '/public/things', { auth: false })
const bareThing = endpoint('GET', '/bare/things', { envelope: 'bare' })

describe('http client · request shape', () => {
  it('resolves the path against /api and the current page, substituting encoded path parameters', async () => {
    const { client, sent } = setup(() => ok({ id: 1 }))

    await client.send(getThingById, { params: { id: 'a b/c' }, parse: identity })

    expect(sent).toHaveLength(1)
    expect(sent[0]?.url).toBe(new URL('/api/things/a%20b%2Fc', window.location.href).href)
    expect(sent[0]?.method).toBe('GET')
  })

  it('honours a custom base URL', async () => {
    const { client, sent } = setup(() => ok(null), { baseUrl: '/gateway' })

    await client.send(getThing, { parse: identity })

    expect(sent[0]?.url).toBe(new URL('/gateway/things', window.location.href).href)
  })

  it('appends the query string', async () => {
    const { client, sent } = setup(() => ok([]))

    await client.send(getThing, { query: { symbol: 'BTC/USDT' }, parse: identity })

    const url = new URL(sent[0]?.url ?? '')
    expect(url.pathname).toBe('/api/things')
    expect(url.searchParams.get('symbol')).toBe('BTC/USDT')
  })

  it('always sends cookies, and sends a JSON body with its content type', async () => {
    const { client, sent } = setup(() => ok({ id: 9 }))

    await client.send(postThing, { body: { name: '新规则', threshold: 3 }, parse: identity })

    expect(sent[0]?.credentials).toBe('include')
    expect(sent[0]?.method).toBe('POST')
    expect(sent[0]?.headers.get('Content-Type')).toBe('application/json')
    expect(sent[0]?.body).toEqual({ name: '新规则', threshold: 3 })
  })

  it('sends no content type and still includes credentials when there is no body', async () => {
    const { client, sent } = setup(() => ok([]))

    await client.send(getThing, { parse: identity })

    expect(sent[0]?.credentials).toBe('include')
    expect(sent[0]?.headers.get('Content-Type')).toBeNull()
  })
})

describe('http client · authorization (behaviour 1)', () => {
  it('sends the in-memory access token as a bearer token', async () => {
    const { client, session, sent } = setup(() => ok([]))
    session.signIn('token-1', 7, session.revision())

    await client.send(getThing, { parse: identity })

    expect(sent[0]?.headers.get('Authorization')).toBe('Bearer token-1')
  })

  it('sends no authorization header when there is no token', async () => {
    const { client, sent } = setup(() => ok([]))

    await client.send(getThing, { parse: identity })

    expect(sent[0]?.headers.get('Authorization')).toBeNull()
  })

  it('never sends the token to an endpoint declared with auth: false', async () => {
    const { client, session, sent } = setup(() => ok({ accepted: true }))
    session.signIn('token-1', 7, session.revision())

    await client.send(publicPost, { body: { username: 'analyst' }, parse: identity })

    expect(sent[0]?.headers.get('Authorization')).toBeNull()
    expect(sent[0]?.credentials).toBe('include')
  })

  it('rejects with kind timeout when the server does not answer within the timeout', async () => {
    const { client, sent } = setup(hang, { timeoutMs: 20 })

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error.kind).toBe('timeout')
    expect(error.endpoint).toBe('GET /things')
    expect(sent[0]?.signal?.aborted).toBe(true)
  })
})

describe('http client · response envelope (behaviour 2)', () => {
  it('hands data to parse when the business code is 200 and resolves with what parse returns [A-T7-18→M69]', async () => {
    const { client } = setup(() => ok({ id: 7, name: 'BTC' }))
    const parse = vi.fn<(data: unknown) => string>(() => 'parsed')

    await expect(client.send(getThing, { parse })).resolves.toBe('parsed')
    expect(parse).toHaveBeenCalledTimes(1)
    expect(parse).toHaveBeenCalledWith({ id: 7, name: 'BTC' }, { source: undefined, fallbackReason: undefined })
  })

  it('hands parse who produced the answer, from the envelope’s source and fallbackReason [FR-37→M92]', async () => {
    const { client } = setup(() =>
      json({ code: 200, data: { x: 1 }, source: 'DETERMINISTIC_FALLBACK', fallbackReason: 'no_provider' }),
    )
    const parse = vi.fn<(data: unknown) => string>(() => 'parsed')

    await client.send(getThing, { parse })
    expect(parse).toHaveBeenCalledWith({ x: 1 }, { source: 'DETERMINISTIC_FALLBACK', fallbackReason: 'no_provider' })
  })

  it('hands undefined to parse for business code 204', async () => {
    const { client } = setup(() => json({ code: 204, message: 'No Content' }))
    const parse = vi.fn<(data: unknown) => string>(() => 'empty')

    await expect(client.send(getThing, { parse })).resolves.toBe('empty')
    expect(parse).toHaveBeenCalledWith(undefined, { source: undefined, fallbackReason: undefined })
  })

  it.each([
    ['an enveloped', getThing],
    ['a bare', bareThing],
  ] as const)(
    'hands undefined to parse for HTTP 204 from %s endpoint without reading a body',
    async (_label, target) => {
      const { client } = setup(() => new Response(null, { status: 204 }))
      const parse = vi.fn<(data: unknown) => string>(() => 'nothing')

      await expect(client.send(target, { parse })).resolves.toBe('nothing')
      expect(parse).toHaveBeenCalledTimes(1)
      expect(parse).toHaveBeenCalledWith(undefined, { source: undefined, fallbackReason: undefined })
    },
  )

  it('rejects business code 401 as unauthorized instead of resolving it [A-T7-17] [A-R7-27]', async () => {
    const { client } = setup(() => json({ code: 401, message: '认证失败，请重新登录', traceId: 'trace-b401' }))

    const error = await rejection(client.send(publicPost, { parse: identity }))

    expect(error).toMatchObject({
      kind: 'unauthorized',
      code: 401,
      traceId: 'trace-b401',
      endpoint: 'POST /public/things',
    })
  })

  it('rejects business code 403 as forbidden instead of resolving it [A-T7-17] [A-R7-27]', async () => {
    const { client } = setup(() => json({ code: 403, message: '权限不足', traceId: 'trace-b403' }))

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'forbidden', code: 403, traceId: 'trace-b403', endpoint: 'GET /things' })
  })

  it('rejects any other business code as a business error carrying the server message [A-S7-18] [A-T7-17] [A-R7-27]', async () => {
    const { client } = setup(() => json({ code: 4001, message: '规则名称已存在', traceId: 'trace-dup' }))
    const parse = vi.fn<(data: unknown) => unknown>(identity)

    const error = await rejection(client.send(postThing, { body: { name: 'x' }, parse }))

    expect(error).toMatchObject({ kind: 'business', code: 4001, traceId: 'trace-dup', endpoint: 'POST /things' })
    expect(error.message).toBe('规则名称已存在')
    expect(parse).not.toHaveBeenCalled()
  })

  it('hands the whole body of a bare endpoint to parse without unwrapping it [A-T7-18→M69]', async () => {
    const { client } = setup(() => json({ status: 'UP', code: 418 }))
    const parse = vi.fn<(data: unknown) => unknown>(identity)

    await expect(client.send(bareThing, { parse })).resolves.toEqual({ status: 'UP', code: 418 })
    expect(parse).toHaveBeenCalledWith({ status: 'UP', code: 418 }, { source: undefined, fallbackReason: undefined })
  })
})

describe('http client · error classification (behaviour 3)', () => {
  it.each([
    [401, 'unauthorized'],
    [403, 'forbidden'],
    [404, 'not-found'],
    [429, 'rate-limited'],
    [500, 'server'],
    [502, 'server'],
    [503, 'server'],
  ] as const)('classifies HTTP %i as %s and keeps the status and trace id', async (status, kind) => {
    const { client, refresh } = setup(() =>
      json({ code: status, message: 'failed', traceId: `trace-${status}` }, status),
    )

    const error = await rejection(client.send(publicPost, { parse: identity }))

    expect(error).toMatchObject({ kind, status, traceId: `trace-${status}`, endpoint: 'POST /public/things' })
    expect(refresh).not.toHaveBeenCalled()
  })

  it('classifies HTTP 400 with an envelope as business, keeping its message and trace id', async () => {
    const { client } = setup(() =>
      json({ code: 400, message: 'username: 长度须在 3 到 20 之间', traceId: 'trace-400' }, 400),
    )

    const error = await rejection(client.send(postThing, { body: { name: 'x' }, parse: identity }))

    expect(error).toMatchObject({
      kind: 'business',
      status: 400,
      code: 400,
      traceId: 'trace-400',
      endpoint: 'POST /things',
    })
    expect(error.message).toBe('username: 长度须在 3 到 20 之间')
  })

  it.each([
    [418, 'business'],
    [499, 'business'],
    [599, 'server'],
  ] as const)('classifies HTTP %i as %s by the shared table', async (status, kind) => {
    const { client } = setup(() => json({ code: status, message: 'failed' }, status))

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind, status })
  })

  it.each([
    [400, 'business'],
    [404, 'not-found'],
    [429, 'rate-limited'],
    [499, 'business'],
    [500, 'server'],
    [503, 'server'],
    [599, 'server'],
    [600, 'business'],
    [4001, 'business'],
    [10001, 'business'],
  ] as const)('classifies business code %i inside an HTTP 200 as %s by the same table', async (code, kind) => {
    const { client } = setup(() => json({ code, message: `业务码 ${code}`, traceId: `trace-code-${code}` }))

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind, code, traceId: `trace-code-${code}`, endpoint: 'GET /things' })
    expect(error.message).toBe(`业务码 ${code}`)
  })

  it('classifies a failed fetch as network', async () => {
    const { client } = setup(() => {
      throw new TypeError('Failed to fetch')
    })

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'network', endpoint: 'GET /things' })
  })

  it('classifies a request aborted by the caller as aborted', async () => {
    const { client, sent } = setup(hang)
    const controller = new AbortController()

    const pending = client.send(getThing, { signal: controller.signal, parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(1))
    controller.abort()
    const error = await rejection(pending)

    expect(error).toMatchObject({ kind: 'aborted', endpoint: 'GET /things' })
  })

  it('classifies a response that parse rejects as a contract error naming the endpoint', async () => {
    const { client } = setup(() =>
      json({ code: 200, message: 'Success', data: { id: 'not-a-number' }, traceId: 'trace-shape' }),
    )

    const error = await rejection(
      client.send(getThingById, {
        params: { id: '1' },
        parse: () => {
          throw new Error('id must be a number')
        },
      }),
    )

    expect(error).toMatchObject({ kind: 'contract', traceId: 'trace-shape', endpoint: 'GET /things/{id}' })
  })
})

describe('http client · 401 renewal and replay (behaviour 5)', () => {
  it('renews once on HTTP 401 and replays the request with the new token [A-S7-17]', async () => {
    const { client, session, refresh, sent } = setup((_sent, index) =>
      index === 0 ? json({ code: 401, message: 'Unauthorized' }, 401) : ok({ id: 1 }),
    )
    session.signIn('old-token', 7, session.revision())

    await expect(client.send(postThing, { body: { name: 'x' }, parse: identity })).resolves.toEqual({ id: 1 })

    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    expect(sent[0]?.headers.get('Authorization')).toBe('Bearer old-token')
    expect(sent[1]?.headers.get('Authorization')).toBe('Bearer fresh-token')
    expect(sent[1]?.method).toBe('POST')
    expect(sent[1]?.body).toEqual({ name: 'x' })
    expect(session.token()).toBe('fresh-token')
  })

  it('renews and replays on business code 401 as well', async () => {
    const { client, session, refresh, sent } = setup((_sent, index) =>
      index === 0 ? json({ code: 401, message: '认证失败，请重新登录' }) : ok(['BTC']),
    )
    session.signIn('old-token', 7, session.revision())

    await expect(client.send(getThing, { parse: identity })).resolves.toEqual(['BTC'])

    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    expect(sent[1]?.headers.get('Authorization')).toBe('Bearer fresh-token')
  })

  it('replays at most once: a second 401 is rejected as unauthorized without another renewal', async () => {
    const { client, session, refresh, sent } = setup(() => json({ code: 401, message: 'Unauthorized' }, 401))
    session.signIn('old-token', 7, session.revision())

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401, endpoint: 'GET /things' })
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    // The renewed token the backend refused is dropped, as a stream drops it.
    expect(session.token()).toBeUndefined()
  })

  it('rejects as unauthorized without replaying when renewal is refused', async () => {
    const { client, session, refresh, sent } = setup(() => json({ code: 401, message: 'Unauthorized' }, 401))
    refresh.mockResolvedValue(null)
    session.signIn('old-token', 7, session.revision())

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401 })
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(1)
  })

  it('does not renew, replay or clear anything for a 401 answering a token that is no longer current [A-S7-16]', async () => {
    const gate = deferred<Response>()
    const { client, session, refresh, sent } = setup(() => gate.promise)
    session.signIn('old-token', 7, session.revision())

    const pending = client.send(getThing, { parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(1))
    session.signIn('new-token', 7, session.revision())
    gate.resolve(json({ code: 401, message: 'Unauthorized' }, 401))
    const error = await rejection(pending)

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401 })
    expect(refresh).not.toHaveBeenCalled()
    expect(sent).toHaveLength(1)
    expect(session.token()).toBe('new-token')
  })

  it('does not renew for a 401 answering a request sent before a sign-out', async () => {
    const gate = deferred<Response>()
    const { client, session, refresh, sent } = setup(() => gate.promise)
    session.signIn('old-token', 7, session.revision())

    const pending = client.send(getThing, { parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(1))
    session.signOut()
    gate.resolve(json({ code: 401, message: 'Unauthorized' }, 401))
    const error = await rejection(pending)

    expect(error.kind).toBe('unauthorized')
    expect(refresh).not.toHaveBeenCalled()
    expect(session.token()).toBeUndefined()
  })

  it('replays with the current token without renewing again when another request of the same session already renewed', async () => {
    const firstGate = deferred<Response>()
    const secondGate = deferred<Response>()
    const { client, session, refresh, sent } = setup((request, index) => {
      if (index === 0) return firstGate.promise
      if (index === 1) return secondGate.promise
      return request.headers.get('Authorization') === 'Bearer fresh-token'
        ? ok(`replayed-${index}`)
        : json({ code: 401, message: 'Unauthorized' }, 401)
    })
    session.signIn('old-token', 7, session.revision())

    const first = client.send(getThing, { parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(1))
    const second = client.send(postThing, { body: { name: 'late' }, parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(2))

    firstGate.resolve(json({ code: 401, message: 'Unauthorized' }, 401))
    await expect(first).resolves.toBe('replayed-2')
    expect(session.token()).toBe('fresh-token')

    secondGate.resolve(json({ code: 401, message: 'Unauthorized' }, 401))
    await expect(second).resolves.toBe('replayed-3')

    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(4)
    expect(sent[1]?.headers.get('Authorization')).toBe('Bearer old-token')
    expect(sent[3]?.headers.get('Authorization')).toBe('Bearer fresh-token')
    expect(sent[3]?.body).toEqual({ name: 'late' })
  })

  it('renews once and replays with the new token when a request sent without a token receives 401', async () => {
    const { client, session, refresh, sent } = setup((_sent, index) =>
      index === 0 ? json({ code: 401, message: 'Unauthorized' }, 401) : ok({ restored: true }),
    )

    await expect(client.send(getThing, { parse: identity })).resolves.toEqual({ restored: true })

    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    expect(sent[0]?.headers.get('Authorization')).toBeNull()
    expect(sent[1]?.headers.get('Authorization')).toBe('Bearer fresh-token')
    expect(session.token()).toBe('fresh-token')
  })

  it('does not renew when an endpoint declared with auth: false answers 401', async () => {
    const { client, session, refresh, sent } = setup(() => json({ code: 401, message: '认证失败' }, 401))
    session.signIn('token-1', 7, session.revision())

    const error = await rejection(client.send(publicPost, { parse: identity }))

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401, endpoint: 'POST /public/things' })
    expect(refresh).not.toHaveBeenCalled()
    expect(sent).toHaveLength(1)
  })

  it('shares one renewal between concurrent requests that both receive 401', async () => {
    const { client, session, refresh, sent } = setup((request) =>
      request.headers.get('Authorization') === 'Bearer old-token'
        ? json({ code: 401, message: 'Unauthorized' }, 401)
        : ok('done'),
    )
    // Renewal takes a moment, so both 401s arrive while it is in flight.
    refresh.mockImplementation(async () => {
      await new Promise<void>((resolve) => setTimeout(resolve, 20))
      return { token: 'fresh-token', subject: 7 }
    })
    session.signIn('old-token', 7, session.revision())

    const results = await Promise.all([
      client.send(getThing, { parse: identity }),
      client.send(postThing, { body: { name: 'y' }, parse: identity }),
    ])

    expect(results).toEqual(['done', 'done'])
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(4)
  })
})

describe('http client · error feedback ownership (behaviour 6)', () => {
  it('shows nothing and navigates nowhere when a request fails [A-S7-19→M69]', async () => {
    const before = window.location.href
    const { client, session } = setup(() => json({ code: 401, message: 'Unauthorized' }, 401))
    session.signIn('old-token', 7, session.revision())

    await rejection(client.send(getThing, { parse: identity }))
    await rejection(client.send(publicPost, { parse: identity }))

    expect(window.location.href).toBe(before)
    expect(document.body.childElementCount).toBe(0)
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(screen.queryByRole('status')).not.toBeInTheDocument()
  })
})

/**
 * A response whose headers have arrived while its body is still streaming: the body sends `chunks`, then
 * closes, fails, or never ends. Like a real fetch, aborting the request's signal fails the body.
 */
function streaming(sent: Sent, chunks: readonly string[], end: 'close' | 'fail' | 'never'): Response {
  const encoder = new TextEncoder()
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
      if (end === 'close') controller.close()
      if (end === 'fail') controller.error(new TypeError('network connection lost'))
      const signal = sent.signal
      signal?.addEventListener('abort', () => {
        const reason: unknown = signal.reason
        controller.error(reason)
      })
    },
  })
  return new Response(body, { status: 200, headers: { 'Content-Type': 'application/json' } })
}

describe('http client · failures while reading the body (behaviour 3)', () => {
  it('classifies a body stream that breaks after the headers arrived as network', async () => {
    const { client } = setup((sent) => streaming(sent, ['{"code":200,"da'], 'fail'))

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'network', endpoint: 'GET /things' })
  })

  it('classifies a body that never finishes as timeout', async () => {
    const { client } = setup((sent) => streaming(sent, ['{"code":200,"da'], 'never'), { timeoutMs: 30 })

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'timeout', endpoint: 'GET /things' })
  })

  it('classifies a caller abort after the headers arrived as aborted instead of resolving', async () => {
    let headersSent = false
    const { client } = setup((sent) => {
      headersSent = true
      return streaming(sent, ['{"code":200,"data":"la'], 'never')
    })
    const controller = new AbortController()

    const pending = client.send(getThing, { signal: controller.signal, parse: identity })
    await vi.waitFor(() => expect(headersSent).toBe(true))
    await new Promise<void>((resolve) => setTimeout(resolve, 10))
    controller.abort()
    const error = await rejection(pending)

    expect(error).toMatchObject({ kind: 'aborted', endpoint: 'GET /things' })
  })

  it('still resolves a body that arrives in several chunks', async () => {
    const { client } = setup((sent) => streaming(sent, ['{"code":200,', '"data":"complete"}'], 'close'))

    await expect(client.send(getThing, { parse: identity })).resolves.toBe('complete')
  })
})

describe('http client · trace id (behaviour 4)', () => {
  it('reads the trace id from the X-Trace-Id header', async () => {
    const { client } = setup(() =>
      json({ code: 503, message: 'Service Unavailable' }, 503, { 'X-Trace-Id': 'trace-from-header' }),
    )

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'server', status: 503, traceId: 'trace-from-header' })
  })

  it('prefers the header over a trace id in the envelope', async () => {
    const { client } = setup(() =>
      json({ code: 4001, message: '规则名称已存在', traceId: 'trace-from-body' }, 200, {
        'X-Trace-Id': 'trace-from-header',
      }),
    )

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'business', traceId: 'trace-from-header' })
  })

  it('reads the header for a bare endpoint', async () => {
    const { client } = setup(() => json({ error: 'Not Found' }, 404, { 'X-Trace-Id': 'trace-bare' }))

    const error = await rejection(client.send(bareThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'not-found', status: 404, traceId: 'trace-bare', endpoint: 'GET /bare/things' })
  })

  it('reads the header for a response that is not JSON', async () => {
    const { client } = setup(
      () =>
        new Response('<html><body>Bad Gateway</body></html>', {
          status: 502,
          headers: { 'Content-Type': 'text/html', 'X-Trace-Id': 'trace-gateway' },
        }),
    )

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'server', status: 502, traceId: 'trace-gateway' })
  })

  it('reads the header for a contract error', async () => {
    const { client } = setup(() =>
      json({ code: 200, message: 'Success', data: { id: 'x' } }, 200, { 'X-Trace-Id': 'trace-contract' }),
    )

    const error = await rejection(
      client.send(getThing, {
        parse: () => {
          throw new Error('id must be a number')
        },
      }),
    )

    expect(error).toMatchObject({ kind: 'contract', traceId: 'trace-contract', endpoint: 'GET /things' })
  })

  it('reads the header for a 401 that cannot be renewed', async () => {
    const { client, refresh } = setup(() =>
      json({ code: 401, message: 'Unauthorized' }, 401, { 'X-Trace-Id': 'trace-401' }),
    )
    refresh.mockResolvedValue(null)

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error).toMatchObject({ kind: 'unauthorized', traceId: 'trace-401' })
  })
})

describe('http client · discarding a refused token (behaviour 5)', () => {
  it('drops the token when renewal fails on the network', async () => {
    const { client, session, refresh } = setup(() => json({ code: 401, message: 'Unauthorized' }, 401))
    refresh.mockRejectedValue(new TypeError('Failed to fetch'))
    session.signIn('refused-token', 7, session.revision())

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error.kind).toBe('unauthorized')
    expect(session.token()).toBeUndefined()
  })

  it('drops the token when renewal is refused', async () => {
    const { client, session, refresh } = setup(() => json({ code: 401, message: 'Unauthorized' }, 401))
    refresh.mockResolvedValue(null)
    session.signIn('refused-token', 7, session.revision())

    const error = await rejection(client.send(getThing, { parse: identity }))

    expect(error.kind).toBe('unauthorized')
    expect(session.token()).toBeUndefined()
  })

  it('drops the token and sends no renewal when a later 401 arrives during the cooldown [A-S7-21]', async () => {
    const lateGate = deferred<Response>()
    const { client, session, refresh, sent } = setup((_sent, index) =>
      index === 1 ? lateGate.promise : json({ code: 401, message: 'Unauthorized' }, 401),
    )
    refresh.mockRejectedValue(new TypeError('Failed to fetch'))
    session.signIn('refused-token', 7, session.revision())

    const first = client.send(getThing, { parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(1))
    const second = client.send(postThing, { body: { name: 'late' }, parse: identity })
    await vi.waitFor(() => expect(sent).toHaveLength(2))
    const firstError = await rejection(first)
    lateGate.resolve(json({ code: 401, message: 'Unauthorized' }, 401))
    const secondError = await rejection(second)

    expect(firstError.kind).toBe('unauthorized')
    expect(secondError.kind).toBe('unauthorized')
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    expect(session.token()).toBeUndefined()
  })

  it('keeps a sign-in made while the renewal was pending [A-S7-20]', async () => {
    const { client, session, refresh, sent } = setup(() => json({ code: 401, message: 'Unauthorized' }, 401))
    let renewalStarted = false
    refresh.mockImplementation(
      (signal) =>
        new Promise((_resolve, reject) => {
          renewalStarted = true
          signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')))
        }),
    )
    session.signIn('refused-token', 7, session.revision())

    const pending = client.send(getThing, { parse: identity })
    await vi.waitFor(() => expect(renewalStarted).toBe(true))
    session.signIn('new-token', 7, session.revision())
    await Promise.allSettled([pending])

    expect(session.token()).toBe('new-token')
    expect(sent.every((request) => request.headers.get('Authorization') !== 'Bearer new-token')).toBe(true)
  })
})

/** A stream's opening frame, with the given status. */
const sse = (status = 200): Response =>
  new Response('event: accepted\ndata: {}\n\n', { status, headers: { 'Content-Type': 'text/event-stream' } })

describe('http client · open, for a response read while it streams', () => {
  const stream = endpoint('POST', '/streams/{id}')
  it('sends the token, cookies, the asked media type and a JSON body, and hands back the response unread', async () => {
    const { client, session, sent } = setup(() => sse())
    session.signIn('token-1', 7, session.revision())

    const response = await client.open(stream, { params: { id: 'a b' }, body: { q: 1 }, accept: 'text/event-stream' })

    expect(response.bodyUsed).toBe(false)
    await expect(response.text()).resolves.toContain('event: accepted')
    expect(sent[0]?.url).toBe(new URL('/api/streams/a%20b', location.href).href)
    expect(sent[0]?.method).toBe('POST')
    expect(sent[0]?.credentials).toBe('include')
    expect(sent[0]?.headers.get('Accept')).toBe('text/event-stream')
    expect(sent[0]?.headers.get('Authorization')).toBe('Bearer token-1')
    expect(sent[0]?.headers.get('Content-Type')).toBe('application/json')
    expect(sent[0]?.body).toEqual({ q: 1 })
  })

  it('hands back any status but 401 for the caller to read, without renewing', async () => {
    const { client, session, refresh } = setup(() => json({ code: 409, message: 'busy' }, 409, { 'Retry-After': '5' }))
    session.signIn('token-1', 7, session.revision())

    const response = await client.open(stream, { params: { id: 'x' }, accept: 'text/event-stream' })

    expect(response.status).toBe(409)
    expect(response.headers.get('Retry-After')).toBe('5')
    expect(refresh).not.toHaveBeenCalled()
  })

  it('renews once on a 401 and sends the same request again with the new token', async () => {
    const { client, session, refresh, sent } = setup((_sent, index) => (index === 0 ? sse(401) : sse()))
    session.signIn('old-token', 7, session.revision())

    const response = await client.open(stream, { params: { id: 'x' }, body: { q: 1 }, accept: 'text/event-stream' })

    expect(response.status).toBe(200)
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    expect(sent[1]?.headers.get('Authorization')).toBe('Bearer fresh-token')
    expect(sent[1]?.body).toEqual({ q: 1 })
  })

  it('rejects as unauthorized when the renewed token is refused as well, renewing only once', async () => {
    const { client, session, refresh, sent } = setup(() => sse(401))
    session.signIn('old-token', 7, session.revision())

    const error = await rejection(client.open(stream, { params: { id: 'x' }, accept: 'text/event-stream' }))

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401, endpoint: 'POST /streams/{id}' })
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(2)
    // The same as a request: the refused renewed token is dropped, the session is not ended.
    expect(session.token()).toBeUndefined()
  })

  it('rejects as unauthorized when the 401 cannot be answered with a renewed token', async () => {
    const { client, session, refresh, sent } = setup(() => sse(401))
    refresh.mockResolvedValue(null)
    session.signIn('old-token', 7, session.revision())

    const error = await rejection(client.open(stream, { params: { id: 'x' }, accept: 'text/event-stream' }))

    expect(error).toMatchObject({ kind: 'unauthorized', status: 401, endpoint: 'POST /streams/{id}' })
    expect(sent).toHaveLength(1)
    expect(session.token()).toBeUndefined()
  })

  it('classifies a failed fetch as network and a cancelled one as aborted', async () => {
    const failed = setup(() => Promise.reject(new TypeError('Failed to fetch')))
    await expect(
      rejection(failed.client.open(stream, { params: { id: 'x' }, accept: 'text/event-stream' })),
    ).resolves.toMatchObject({
      kind: 'network',
    })

    const controller = new AbortController()
    const hanging = setup(hang)
    const pending = hanging.client.open(stream, {
      params: { id: 'x' },
      accept: 'text/event-stream',
      signal: controller.signal,
    })
    controller.abort()
    await expect(rejection(pending)).resolves.toMatchObject({ kind: 'aborted' })
  })
})

describe('http client · a request with its own time limit', () => {
  it('waits as long as the request asks rather than the client default', async () => {
    vi.useFakeTimers()
    try {
      const { client } = setup(hang, { timeoutMs: 1_000 })
      const pending = rejection(client.send(getThing, { parse: identity, timeoutMs: 5_000 }))
      await vi.advanceTimersByTimeAsync(2_000)
      let settled = false
      void pending.finally(() => {
        settled = true
      })
      await Promise.resolve()
      expect(settled).toBe(false)
      await vi.advanceTimersByTimeAsync(3_000)
      await expect(pending).resolves.toMatchObject({ kind: 'timeout', message: 'No response within 5000 ms.' })
    } finally {
      vi.useRealTimers()
    }
  })
})

/** `/things` refuses every token; anything else accepts the renewed one. */
function refusingThings() {
  let clock = 1_000_000
  const context = setup(
    (sent) => {
      if (sent.url.endsWith('/api/things') || sent.url.includes('/api/streams/')) {
        return json({ code: 401, message: 'Unauthorized' }, 401)
      }
      return sent.headers.get('Authorization') === null ? json({ code: 401 }, 401) : ok('fine')
    },
    { now: () => clock },
  )
  context.session.signIn('old-token', 7, context.session.revision())
  return {
    ...context,
    advance: (ms: number) => {
      clock += ms
    },
  }
}

describe('http client · an endpoint that refuses a renewed token', () => {
  const stream = endpoint('POST', '/streams/{id}')

  const getOther = endpoint('GET', '/others')

  it('hands its 401s straight back for thirty seconds, without renewing on every poll', async () => {
    const { client, refresh, sent, advance } = refusingThings()
    await rejection(client.send(getThing, { parse: identity }))
    expect(refresh).toHaveBeenCalledTimes(1)

    // Polled again: one request, refused, no renewal.
    advance(5_000)
    expect(await rejection(client.send(getThing, { parse: identity }))).toMatchObject({ kind: 'unauthorized' })
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(3)

    // Past the pause it is tried with a renewed token again.
    advance(25_000)
    await rejection(client.send(getThing, { parse: identity }))
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('pauses only that endpoint: another one still renews the dropped token and goes on', async () => {
    const { client, refresh } = refusingThings()
    await rejection(client.send(getThing, { parse: identity }))

    await expect(client.send(getOther, { parse: identity })).resolves.toBe('fine')
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('ends the pause as soon as the endpoint answers', async () => {
    let refusing = true
    const { client, session, refresh } = setup((sent) =>
      refusing || sent.headers.get('Authorization') === null ? json({ code: 401 }, 401) : ok('fine'),
    )
    session.signIn('old-token', 7, session.revision())
    await rejection(client.send(getThing, { parse: identity }))
    refusing = false
    // Paused, so it is sent without a token and refused; then signed in afresh it answers.
    await rejection(client.send(getThing, { parse: identity }))
    session.signIn('new-token', 7, session.revision())
    await expect(client.send(getThing, { parse: identity })).resolves.toBe('fine')
    expect(refresh).toHaveBeenCalledTimes(1)

    refusing = true
    await rejection(client.send(getThing, { parse: identity }))
    expect(refresh).toHaveBeenCalledTimes(2)
  })

  it('pauses a stream the same way', async () => {
    const { client, refresh, sent, advance } = refusingThings()
    await rejection(client.open(stream, { params: { id: 'x' }, accept: 'text/event-stream' }))
    expect(refresh).toHaveBeenCalledTimes(1)

    advance(5_000)
    expect(await rejection(client.open(stream, { params: { id: 'x' }, accept: 'text/event-stream' }))).toMatchObject({
      kind: 'unauthorized',
      status: 401,
    })
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(sent).toHaveLength(3)
  })
})
