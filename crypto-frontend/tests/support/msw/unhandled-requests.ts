import type { SetupServer } from 'msw/node'

export interface UnhandledRequestGuard {
  /** Throws, listing every request since the last call that no handler answered. */
  assertNoneSince(): void
}

/**
 * MSW's own `onUnhandledFrame: 'error'` only makes the request reject, which a component under test
 * (or TanStack Query) catches and renders as an error state — so the test could still pass.
 * This guard records unhandled requests so the test run can fail on them explicitly.
 */
export function guardUnhandledRequests(server: SetupServer): UnhandledRequestGuard {
  const unhandled: string[] = []
  server.events.on('request:unhandled', ({ request }) => {
    unhandled.push(`${request.method} ${request.url}`)
  })
  return {
    assertNoneSince() {
      if (unhandled.length === 0) return
      const requests = unhandled.splice(0)
      throw new Error(
        `The test made ${requests.length} request(s) without a matching MSW handler:\n  ${requests.join('\n  ')}\n` +
          'Register a handler with server.use(...) built from a recorded sample.',
      )
    },
  }
}
