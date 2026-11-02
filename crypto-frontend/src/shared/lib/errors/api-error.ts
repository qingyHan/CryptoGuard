/**
 * Every way a request can fail, as one discriminated union so the UI decides per kind how to show it
 * (a forbidden request is a permission state, not a toast).
 */
export type ApiErrorKind =
  | 'unauthorized'
  | 'forbidden'
  | 'rate-limited'
  | 'not-found'
  | 'business'
  | 'server'
  | 'network'
  | 'timeout'
  | 'aborted'
  | 'contract'

export interface ApiErrorDetails {
  kind: ApiErrorKind
  /** `POST /auth/login` */
  endpoint: string
  message: string
  /** HTTP status, when a response arrived. */
  status?: number | undefined
  /** `ApiResponse.code`, when the body carried one. */
  code?: number | undefined
  /** The request's trace id (`X-Trace-Id`), to match the failure with the backend's logs. */
  traceId?: string | undefined
  /** `ApiResponse.message` as the backend wrote it, when it gave one; the only text fit to show users. */
  serverMessage?: string | undefined
}

export class ApiError extends Error {
  readonly kind: ApiErrorKind
  readonly endpoint: string
  readonly status: number | undefined
  readonly code: number | undefined
  readonly traceId: string | undefined
  readonly serverMessage: string | undefined

  constructor(details: ApiErrorDetails, options?: { cause?: unknown }) {
    super(details.message, options)
    this.name = 'ApiError'
    this.kind = details.kind
    this.endpoint = details.endpoint
    this.status = details.status
    this.code = details.code
    this.traceId = details.traceId
    this.serverMessage = details.serverMessage
  }
}

/**
 * The kind of failure a status means, whether it came as the HTTP status or as `ApiResponse.code`.
 * Only 500–599 is a server failure: the backend also uses its own business codes (4001, 10001, …),
 * which are business failures whatever their size.
 */
export function kindOfStatus(status: number): ApiErrorKind {
  if (status === 401) return 'unauthorized'
  if (status === 403) return 'forbidden'
  if (status === 404) return 'not-found'
  if (status === 429) return 'rate-limited'
  if (status >= 500 && status <= 599) return 'server'
  return 'business'
}

/** Whether a read failed because the account may not read it, as opposed to it being unavailable now. */
export const isAccessDenied = (error: unknown): boolean =>
  error instanceof ApiError && (error.kind === 'unauthorized' || error.kind === 'forbidden')
