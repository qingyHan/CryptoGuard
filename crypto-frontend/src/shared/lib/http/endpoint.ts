export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'

/**
 * How a response body is shaped: most endpoints wrap their data in `ApiResponse` (`{ code, message,
 * data, traceId, … }`); a few return the bare object (the data-flow monitor, the AI settings).
 */
type Envelope = 'api-response' | 'bare'

export interface Endpoint {
  method: HttpMethod
  /** Relative to the API base, with `{name}` for path parameters: `/alerts/{alertId}`. */
  path: string
  envelope: Envelope
  /** Whether the request carries the access token and may renew it on 401. */
  auth: boolean
}

export interface EndpointOptions {
  envelope?: Envelope
  auth?: boolean
}

/**
 * Declares a backend endpoint. Declarations live only in `src/domains/<domain>/api/endpoints.ts` and
 * are written with literal arguments, so the contract gate can read every one of them.
 */
export function endpoint(method: HttpMethod, path: string, options: EndpointOptions = {}): Endpoint {
  return { method, path, envelope: options.envelope ?? 'api-response', auth: options.auth ?? true }
}

/** `POST /auth/login`: how an endpoint is named in errors and telemetry. */
export const endpointName = (target: Endpoint): string => `${target.method} ${target.path}`
