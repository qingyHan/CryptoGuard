/**
 * Frontend error reports: every failure the page did not handle (a render, a route, a promise nobody
 * awaited) becomes one structured record. The same failure (scope, message and the first frame of its
 * stack) within ten seconds is kept but not sent again; the last fifty records stay in memory for a
 * support session to read. Nothing leaves the browser unless a reporting address is configured.
 */

export interface FrontendError {
  /** This page's count of records, from 1: tells apart two records of the same failure. */
  id: number
  /** Where it was caught: `route`, `panel:<title>`, `react`, `window`, `promise`. */
  scope: string
  message: string
  stack: string | undefined
  /** What the catcher knew besides the error: a component stack, a request's trace id; plain JSON. */
  extra: Readonly<Record<string, unknown>>
  url: string
  userAgent: string
  at: number
}

export interface ErrorReporterOptions {
  now: () => number
  /** Where the page is, for the record. */
  url: () => string
  userAgent: string
  /** Hands a new (not repeated) record on; by default nothing is sent. */
  send?: ((record: FrontendError) => void) | undefined
}

export interface ErrorReporter {
  report: (scope: string, error: unknown, extra?: Readonly<Record<string, unknown>>) => FrontendError
  /** The latest records, oldest first. */
  recent: () => readonly FrontendError[]
}

const KEEP = 50
const REPEAT_MS = 10_000

const isRecord = (value: unknown): value is Readonly<Record<string, unknown>> =>
  typeof value === 'object' && value !== null

/** Text for any value, never throwing: JSON where it can be written as JSON (no cycles, no BigInt). */
function textOf(value: unknown): string {
  try {
    return JSON.stringify(value) ?? String(value)
  } catch {
    return Object.prototype.toString.call(value)
  }
}

/** `value` as plain JSON, or its text where it cannot be: a record must always be sendable. */
function plain(value: unknown): unknown {
  try {
    const text = JSON.stringify(value)
    return text === undefined ? String(value) : (JSON.parse(text) as unknown)
  } catch {
    return textOf(value)
  }
}

function summarise(error: unknown): { message: string; stack: string | undefined; extra: Record<string, unknown> } {
  if (error instanceof Error) {
    // A request failure carries the endpoint and the backend's trace id, to match the backend's logs.
    const extra: Record<string, unknown> = {}
    if (isRecord(error)) {
      for (const key of ['kind', 'endpoint', 'status', 'traceId'] as const) {
        if (key in error && error[key] !== undefined) extra[key] = error[key]
      }
    }
    return { message: `${error.name}: ${error.message}`, stack: error.stack, extra }
  }
  return {
    message: typeof error === 'string' ? error : textOf(error),
    stack: undefined,
    extra: {},
  }
}

export function createErrorReporter({ now, url, userAgent, send }: ErrorReporterOptions): ErrorReporter {
  const kept: FrontendError[] = []
  let count = 0
  // When each failure was last sent; only the last ten seconds matter, so older ones are dropped.
  const lastSent = new Map<string, number>()
  // One error object reaches several catchers (a render error: the boundary, then React's root hook).
  const seen = new WeakSet<object>()

  return {
    report(scope, error, extra = {}) {
      const described = summarise(error)
      const record: FrontendError = {
        id: count + 1,
        scope,
        message: described.message,
        stack: described.stack,
        extra: Object.fromEntries(
          Object.entries({ ...described.extra, ...extra }).map(([key, value]) => [key, plain(value)]),
        ),
        url: url(),
        userAgent,
        at: now(),
      }
      if (typeof error === 'object' && error !== null) {
        if (seen.has(error)) return record
        seen.add(error)
      }
      count += 1
      kept.push(record)
      if (kept.length > KEEP) kept.shift()
      for (const [signature, at] of lastSent) if (record.at - at >= REPEAT_MS) lastSent.delete(signature)
      const signature = [scope, record.message, record.stack?.split('\n')[1]?.trim() ?? ''].join('|')
      const last = lastSent.get(signature)
      if (last !== undefined && record.at - last < REPEAT_MS) return record
      lastSent.set(signature, record.at)
      // Reporting runs inside the page's own error handlers: a failure to send must not become another.
      try {
        send?.(record)
      } catch {
        // The record stays in recent(), where the diagnostics section shows it.
      }
      return record
    },
    recent: () => [...kept],
  }
}
