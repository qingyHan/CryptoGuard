/**
 * The one way the application talks to the backend's REST API. It attaches the in-memory access
 * token, sends the refresh cookie (`credentials: 'include'`), unwraps `ApiResponse`, classifies every
 * failure — including one while reading the body — as an ApiError carrying the backend's trace id,
 * and on a 401 renews the token once and replays the request, but only while the session the request
 * was sent under is still the tab's session, so a response for an older identity never renews or
 * replaces a newer one. It shows nothing to the user: how a failure appears is the caller's decision.
 */
import type { Transport } from '../platform'
import type { Session } from '../session'
import { ApiError, kindOfStatus, type ApiErrorKind } from '@/shared/lib/errors'
import { endpointName, type Endpoint } from './endpoint'

type QueryValue = string | number | boolean | undefined

interface SendOptions<T> {
  /** Values for the `{name}` placeholders in the endpoint's path. */
  params?: Readonly<Record<string, string | number>>
  /** Query-string values; undefined ones are left out. */
  query?: Readonly<Record<string, QueryValue>>
  /** Sent as JSON. */
  body?: unknown
  signal?: AbortSignal
  /** How long this request may take, when not the client's default (an investigation takes longer). */
  timeoutMs?: number
  /** Turns the unwrapped data into the caller's type, throwing when it does not fit. */
  parse: (data: unknown, origin: ResponseOrigin) => T
}

/**
 * Who produced an answer, from the envelope (`ApiResponse.source` / `fallbackReason`): the cognition
 * endpoints say whether the sidecar answered or a deterministic fallback did, and why (FR-37).
 */
export interface ResponseOrigin {
  source: string | undefined
  fallbackReason: string | undefined
}

const NO_ORIGIN: ResponseOrigin = { source: undefined, fallbackReason: undefined }

interface OpenOptions {
  /** Values for the `{name}` placeholders in the endpoint's path. */
  params?: Readonly<Record<string, string | number>>
  /** Sent as JSON. */
  body?: unknown
  /** Ends the request, including the reading of its body. */
  signal?: AbortSignal
  /** The media type asked for, such as `text/event-stream`. */
  accept: string
}

export interface HttpClient {
  send<T>(target: Endpoint, options: SendOptions<T>): Promise<T>
  /**
   * Sends a request and hands back the response unread, as soon as its headers arrive: for a body that
   * is read while it streams (server-sent events). The token, the cookies and the renewal on a 401 work
   * as for `send`; every other status, and the body, are the caller's to read. There is no timeout:
   * the caller's signal ends the request. A failure before any response is an ApiError (`network` or
   * `aborted`), as is a 401 that no renewed token could answer, or that the renewed token got as well
   * (`unauthorized`; that renewed token is then dropped, as `send` drops it).
   */
  open(target: Endpoint, options: OpenOptions): Promise<Response>
}

export interface HttpClientOptions {
  session: Session
  /** Prefix of every path; same-origin, so the browser sends the refresh cookie (Path=/api/auth). */
  baseUrl?: string
  timeoutMs?: number
  /** Defaults to the global fetch, looked up on every request. */
  fetch?: typeof fetch
  /** The clock for the pause after an endpoint refused a renewed token; defaults to Date.now. */
  now?: () => number
}

const DEFAULT_TIMEOUT_MS = 30_000
/**
 * How long an endpoint that refused a freshly renewed token gets its 401s handed straight back, with no
 * renewal: a backend fault on one polled endpoint would otherwise renew (and rotate the refresh
 * credential) on every poll.
 */
const REFUSED_PAUSE_MS = 30_000
/** Where the backend puts the request's trace id (TraceIdMdcFilter); `ApiResponse.traceId` stays empty. */
const TRACE_HEADER = 'X-Trace-Id'

interface Envelope {
  code: number
  message?: unknown
  data?: unknown
  traceId?: unknown
  source?: unknown
  fallbackReason?: unknown
}

const isEnvelope = (body: unknown): body is Envelope =>
  typeof body === 'object' && body !== null && 'code' in body && typeof body.code === 'number'

const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.length > 0 ? value : undefined

function buildPath(target: Endpoint, params: SendOptions<unknown>['params']): string {
  return target.path.replace(/\{(\w+)\}/g, (_, name: string) => {
    const value = params?.[name]
    if (value === undefined) throw new TypeError(`${endpointName(target)} needs the path parameter "${name}".`)
    return encodeURIComponent(String(value))
  })
}

function buildQuery(query: SendOptions<unknown>['query']): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(query ?? {})) if (value !== undefined) search.append(key, String(value))
  const text = search.toString()
  return text === '' ? '' : `?${text}`
}

/** A JSON body, `undefined` for an empty one, or `invalid` when the text is not JSON. */
function parseJson(text: string): { value: unknown } | 'invalid' {
  if (text.trim() === '') return { value: undefined }
  try {
    return { value: JSON.parse(text) as unknown }
  } catch {
    return 'invalid'
  }
}

/** What one request on the wire produced: the unwrapped data, who produced it, and the response's trace id. */
interface Delivery {
  data: unknown
  origin: ResponseOrigin
  traceId: string | undefined
}

/** The caller's parse step; a shape it rejects is a contract failure of the endpoint. */
const parsed = <T>(target: Endpoint, request: SendOptions<T>, delivery: Delivery): T => {
  try {
    return request.parse(delivery.data, delivery.origin)
  } catch (error) {
    throw new ApiError(
      {
        kind: 'contract',
        endpoint: endpointName(target),
        message: 'The response does not have the expected shape.',
        traceId: delivery.traceId,
      },
      { cause: error },
    )
  }
}

function requestAborted(target: Endpoint): ApiError {
  return new ApiError({ kind: 'aborted', endpoint: endpointName(target), message: 'The request was cancelled.' })
}

function requireActiveRequest(target: Endpoint, signal: AbortSignal | undefined): void {
  if (signal?.aborted === true) throw requestAborted(target)
}

export function createHttpClient(options: HttpClientOptions): HttpClient {
  const { session } = options
  const baseUrl = options.baseUrl ?? '/api'
  const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS
  const now = options.now ?? Date.now
  // Endpoints that refused a renewed token, until when their 401s are not answered by renewing.
  const refusedUntil = new Map<string, number>()
  const paused = (target: Endpoint): boolean => {
    const until = refusedUntil.get(endpointName(target))
    if (until === undefined) return false
    if (now() < until) return true
    refusedUntil.delete(endpointName(target))
    return false
  }
  /** The renewed token was refused as well: dropped, the session kept, the endpoint paused. */
  const refusedAgain = (target: Endpoint, renewed: string, revision: number): void => {
    session.discard(renewed, revision)
    refusedUntil.set(endpointName(target), now() + REFUSED_PAUSE_MS)
  }

  /** One request on the wire, body included; resolves the unwrapped data or rejects with an ApiError. */
  const attempt = async (
    target: Endpoint,
    request: SendOptions<unknown>,
    token: string | undefined,
  ): Promise<Delivery> => {
    const name = endpointName(target)
    let traceId: string | undefined
    const fail = (
      kind: ApiErrorKind,
      message: string,
      extra: { status?: number; code?: number; serverMessage?: string | undefined } = {},
      cause?: unknown,
    ): never => {
      throw new ApiError(
        {
          kind,
          endpoint: name,
          message,
          status: extra.status,
          code: extra.code,
          traceId,
          serverMessage: extra.serverMessage,
        },
        { cause },
      )
    }

    const headers: Record<string, string> = { Accept: 'application/json' }
    if (request.body !== undefined) headers['Content-Type'] = 'application/json'
    if (target.auth && token !== undefined) headers['Authorization'] = `Bearer ${token}`

    // The caller's signal and the timeout both end the request until its body has been read; which one
    // did decides the error kind.
    const controller = new AbortController()
    let timedOut = false
    const limit = request.timeoutMs ?? timeoutMs
    const timer = setTimeout(() => {
      timedOut = true
      controller.abort()
    }, limit)
    const abortFromCaller = (): void => {
      controller.abort()
    }
    if (request.signal?.aborted === true) controller.abort()
    request.signal?.addEventListener('abort', abortFromCaller)
    const interrupted = (error: unknown): never => {
      if (request.signal?.aborted === true) return fail('aborted', 'The request was cancelled.', {}, error)
      if (timedOut) return fail('timeout', `No response within ${String(limit)} ms.`, {}, error)
      return fail('network', 'The server could not be reached.', {}, error)
    }

    try {
      const url = new URL(`${baseUrl}${buildPath(target, request.params)}${buildQuery(request.query)}`, location.href)
      let response: Response
      let text: string
      try {
        const send = options.fetch ?? fetch
        response = await send(url.href, {
          method: target.method,
          headers,
          credentials: 'include',
          signal: controller.signal,
          ...(request.body === undefined ? {} : { body: JSON.stringify(request.body) }),
        })
        traceId = textOf(response.headers.get(TRACE_HEADER))
        // 204 No Content: nothing to read, whatever the endpoint's envelope.
        text = response.status === 204 ? '' : await response.text()
      } catch (error) {
        return interrupted(error)
      }
      // A body that arrived after the caller gave up, or after the deadline, answers no one.
      if (controller.signal.aborted) return interrupted(controller.signal.reason)

      if (response.status === 204) return { data: undefined, origin: NO_ORIGIN, traceId }
      const body = parseJson(text)
      const envelope = body !== 'invalid' && isEnvelope(body.value) ? body.value : undefined
      traceId ??= textOf(envelope?.traceId)
      const serverMessage = textOf(envelope?.message)

      if (!response.ok) {
        return fail(kindOfStatus(response.status), serverMessage ?? `HTTP ${String(response.status)} from ${name}.`, {
          status: response.status,
          serverMessage,
          ...(envelope === undefined ? {} : { code: envelope.code }),
        })
      }
      if (body === 'invalid') return fail('contract', 'The response is not JSON.', { status: response.status })
      if (target.envelope === 'bare') return { data: body.value, origin: NO_ORIGIN, traceId }
      if (envelope === undefined) {
        return fail('contract', 'The response is not an ApiResponse.', { status: response.status })
      }
      if (envelope.code !== 200 && envelope.code !== 204) {
        return fail(kindOfStatus(envelope.code), serverMessage ?? `Code ${String(envelope.code)} from ${name}.`, {
          status: response.status,
          code: envelope.code,
          serverMessage,
        })
      }
      return {
        data: envelope.data,
        origin: { source: textOf(envelope.source), fallbackReason: textOf(envelope.fallbackReason) },
        traceId,
      }
    } finally {
      clearTimeout(timer)
      request.signal?.removeEventListener('abort', abortFromCaller)
    }
  }

  /** End this request's wait without cancelling the renewal shared by the rest of the session. */
  const refreshForRequest = async (target: Endpoint, signal: AbortSignal | undefined): Promise<boolean> => {
    if (signal === undefined) return session.refreshOnce()
    requireActiveRequest(target, signal)
    let rejectWait: (error: ApiError) => void
    const cancelled = new Promise<never>((_, reject) => {
      rejectWait = reject
    })
    const abort = (): void => rejectWait(requestAborted(target))
    signal.addEventListener('abort', abort, { once: true })
    try {
      return await Promise.race([session.refreshOnce(), cancelled])
    } finally {
      signal.removeEventListener('abort', abort)
    }
  }

  /**
   * After a 401 to a request sent with `dispatched` under `revision`: the token to replay it with once,
   * or undefined when there is none. Only while the session it was sent under is still the tab's session.
   */
  const tokenToReplay = async (
    target: Endpoint,
    dispatched: string | undefined,
    revision: number,
    signal: AbortSignal | undefined,
  ): Promise<string | undefined> => {
    requireActiveRequest(target, signal)
    if (session.revision() !== revision) return undefined
    // Another request may already have renewed the token while this one was in flight.
    const alreadyRenewed = session.token() !== undefined && session.token() !== dispatched
    if (!alreadyRenewed && !(await refreshForRequest(target, signal))) {
      // The backend refused the token and no new one could be had: stop sending it.
      if (dispatched !== undefined) session.discard(dispatched, revision)
      return undefined
    }
    requireActiveRequest(target, signal)
    const renewed = session.token()
    if (renewed === undefined || renewed === dispatched || session.revision() !== revision) return undefined
    return renewed
  }

  /** One request whose response is handed back unread; fails only when no response arrives. */
  const dispatch = async (target: Endpoint, request: OpenOptions, token: string | undefined): Promise<Response> => {
    const headers: Record<string, string> = { Accept: request.accept }
    if (request.body !== undefined) headers['Content-Type'] = 'application/json'
    if (target.auth && token !== undefined) headers['Authorization'] = `Bearer ${token}`
    const url = new URL(`${baseUrl}${buildPath(target, request.params)}`, location.href)
    try {
      const send = options.fetch ?? fetch
      return await send(url.href, {
        method: target.method,
        headers,
        credentials: 'include',
        ...(request.signal === undefined ? {} : { signal: request.signal }),
        ...(request.body === undefined ? {} : { body: JSON.stringify(request.body) }),
      })
    } catch (error) {
      const aborted = request.signal?.aborted === true
      throw new ApiError(
        {
          kind: aborted ? 'aborted' : 'network',
          endpoint: endpointName(target),
          message: aborted ? 'The request was cancelled.' : 'The server could not be reached.',
        },
        { cause: error },
      )
    }
  }

  return {
    async send<T>(target: Endpoint, request: SendOptions<T>): Promise<T> {
      const revision = session.revision()
      const dispatched = session.token()
      try {
        const delivered = parsed(target, request, await attempt(target, request, dispatched))
        refusedUntil.delete(endpointName(target))
        return delivered
      } catch (error) {
        // A 401 is answered by renewing the token and replaying the request once.
        if (!(error instanceof ApiError && error.kind === 'unauthorized' && target.auth)) throw error
        if (paused(target)) throw error
        const renewed = await tokenToReplay(target, dispatched, revision, request.signal)
        if (renewed === undefined) throw error
        try {
          const delivered = parsed(target, request, await attempt(target, request, renewed))
          refusedUntil.delete(endpointName(target))
          return delivered
        } catch (again) {
          if (again instanceof ApiError && again.kind === 'unauthorized') refusedAgain(target, renewed, revision)
          throw again
        }
      }
    },

    async open(target: Endpoint, request: OpenOptions): Promise<Response> {
      const revision = session.revision()
      const dispatched = session.token()
      const response = await dispatch(target, request, dispatched)
      if (response.status !== 401 || !target.auth) {
        if (response.status !== 401) refusedUntil.delete(endpointName(target))
        return response
      }
      // The authentication layer refused the request before the endpoint saw it: renewing the token and
      // sending it again once cannot repeat anything the server did.
      await response.body?.cancel()
      const renewed = paused(target) ? undefined : await tokenToReplay(target, dispatched, revision, request.signal)
      if (renewed === undefined) {
        throw new ApiError({
          kind: 'unauthorized',
          endpoint: endpointName(target),
          message: 'The token was refused and could not be renewed.',
          status: 401,
          traceId: textOf(response.headers.get(TRACE_HEADER)),
        })
      }
      const replayed = await dispatch(target, request, renewed)
      if (replayed.status !== 401) {
        refusedUntil.delete(endpointName(target))
        return replayed
      }
      // Refused again with a fresh token, as `send` handles it: the token is dropped (the next request
      // renews again), the session is not ended over one endpoint's refusal, and the endpoint is paused.
      refusedAgain(target, renewed, revision)
      await replayed.body?.cancel()
      throw new ApiError({
        kind: 'unauthorized',
        endpoint: endpointName(target),
        message: 'The renewed token was refused as well.',
        status: 401,
        traceId: textOf(replayed.headers.get(TRACE_HEADER)),
      })
    },
  }
}

const clients = new WeakMap<Transport, HttpClient>()

/** A handle for `client` that can be passed through pages and routes without exposing `send`. */
export function transportOf(client: HttpClient): Transport {
  const transport: Transport = Object.freeze({ kind: 'transport' })
  clients.set(transport, client)
  return transport
}

/** The client behind a handle made by `transportOf`. */
export function clientOf(transport: Transport): HttpClient {
  const client = clients.get(transport)
  if (client === undefined) throw new TypeError('This transport was not created by transportOf.')
  return client
}
