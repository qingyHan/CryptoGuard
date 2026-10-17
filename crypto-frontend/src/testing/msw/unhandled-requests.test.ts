import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'

import { server, unhandledRequests } from './server'

// Exercises the same guard that setup.ts checks after every test. Each test drains it itself;
// without that call, setup.ts would fail the first test (verified when this file was written).
describe('unhandled request guard', () => {
  it('reports a request no handler answered, even when the caller swallowed the network error', async () => {
    const outcome = await fetch('http://localhost/api/unknown?page=2').then(
      () => 'resolved',
      () => 'rejected',
    )
    expect(outcome).toBe('rejected')
    expect(() => unhandledRequests.assertNoneSince()).toThrow(
      'The test made 1 request(s) without a matching MSW handler:\n  GET http://localhost/api/unknown?page=2',
    )
  })

  it('stays quiet when every request was handled, and does not repeat earlier reports', async () => {
    server.use(http.get('http://localhost/api/known', () => HttpResponse.json({ ok: true })))
    const response = await fetch('http://localhost/api/known')
    expect(await response.json()).toEqual({ ok: true })
    expect(() => unhandledRequests.assertNoneSince()).not.toThrow()
  })
})
