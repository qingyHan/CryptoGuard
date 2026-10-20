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
  /** Turns the unwrapped data into the caller's type, throwing when it does not fit. */
  parse: (data: unknown) => T
}

export interface HttpClient {
  send<T>(target: Endpoint, options: SendOptions<T>): Promise<T>
}

export interface HttpClientOptions {
  session: Session
  /** Prefix of every path; same-origin, so the browser sends the refresh cookie (Path=/api/auth). */
  baseUrl?: string
  timeoutMs?: number
  /** Defaults to the global fetch, looked up on every request. */
  fetch?: typeof fetch
}

const DEFAULT_TIMEOUT_MS = 30_000
/** Where the backend puts the request's trace id (TraceIdMdcFilter); `ApiResponse.traceId` stays empty. */
const TRACE_HEADER = 'X-Trace-Id'

interface Envelope {
  code: number
  message?: unknown
  data?: unknown
  traceId?: unknown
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

/** What one request on the wire produced: the unwrapped data and the response's trace id. */
interface Delivery {
  data: unknown
  traceId: string | undefined
}

/** The caller's parse step; a shape it rejects is a contract failure of the endpoint. */
const parsed = <T>(target: Endpoint, request: SendOptions<T>, delivery: Delivery): T => {
  try {
    return request.parse(delivery.data)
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

export function createHttpClient(options: HttpClientOptions): HttpClient {
  const { session } = options
  const baseUrl = options.baseUrl ?? '/api'
  const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS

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
    const timer = setTimeout(() => {
      timedOut = true
      controller.abort()
    }, timeoutMs)
    const abortFromCaller = (): void => {
      controller.abort()
    }
    if (request.signal?.aborted === true) controller.abort()
    request.signal?.addEventListener('abort', abortFromCaller)
    const interrupted = (error: unknown): never => {
      if (request.signal?.aborted === true) return fail('aborted', 'The request was cancelled.', {}, error)
      if (timedOut) return fail('timeout', `No response within ${String(timeoutMs)} ms.`, {}, error)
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

      if (response.status === 204) return { data: undefined, traceId }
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
      if (target.envelope === 'bare') return { data: body.value, traceId }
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
      return { data: envelope.data, traceId }
    } finally {
      clearTimeout(timer)
      request.signal?.removeEventListener('abort', abortFromCaller)
    }
  }

  return {
    async send<T>(target: Endpoint, request: SendOptions<T>): Promise<T> {
      const revision = session.revision()
      const dispatched = session.token()
      try {
        return parsed(target, request, await attempt(target, request, dispatched))
      } catch (error) {
        // A 401 is answered by renewing the token and replaying the request once — but only while the
        // session it was sent under is still the tab's session.
        const renewable =
          error instanceof ApiError && error.kind === 'unauthorized' && target.auth && session.revision() === revision
        if (!renewable) throw error
        // Another request may already have renewed the token while this one was in flight.
        const alreadyRenewed = session.token() !== undefined && session.token() !== dispatched
        if (!alreadyRenewed && !(await session.refreshOnce())) {
          // The backend refused the token and no new one could be had: stop sending it.
          if (dispatched !== undefined) session.discard(dispatched, revision)
          throw error
        }
        const renewed = session.token()
        if (renewed === undefined || renewed === dispatched || session.revision() !== revision) throw error
        return parsed(target, request, await attempt(target, request, renewed))
      }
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
