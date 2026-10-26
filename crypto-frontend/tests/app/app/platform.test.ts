import { QueryClient } from '@tanstack/react-query'
import { http, HttpResponse } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { ApiError, clientOf, endpoint } from '@/shared/lib/http'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'

import { createPlatform, invalidatedDestination, reportErrorsTo } from '@/app/platform'
import { reportFrontendError } from '@/shared/lib/telemetry'

function parse(destination: string): URL {
  return new URL(destination, 'http://app.test')
}

describe('invalidatedDestination (behaviour 13)', () => {
  it.each(['session-changed', 'signed-out'] as const)(
    'sends a tab elsewhere to the login page with reason %s and the current path and query as redirect',
    (reason) => {
      const url = parse(invalidatedDestination(reason, { pathname: '/dashboard', search: '?x=1' }))

      expect(url.pathname).toBe('/login')
      expect(url.searchParams.get('reason')).toBe(reason)
      expect(url.searchParams.get('redirect')).toBe('/dashboard?x=1')
    },
  )

  it('uses the path alone as redirect when there is no query', () => {
    const url = parse(invalidatedDestination('signed-out', { pathname: '/alerts', search: '' }))

    expect(url.searchParams.get('redirect')).toBe('/alerts')
  })

  it('keeps the redirect a login page already carries', () => {
    const url = parse(
      invalidatedDestination('session-changed', {
        pathname: '/login',
        search: '?redirect=%2Falerts%3Fstatus%3Dopen&reason=expired',
      }),
    )

    expect(url.pathname).toBe('/login')
    expect(url.searchParams.get('reason')).toBe('session-changed')
    expect(url.searchParams.get('redirect')).toBe('/alerts?status=open')
    expect(url.searchParams.getAll('reason')).toEqual(['session-changed'])
  })

  it('carries no redirect from a login page that had none', () => {
    const url = parse(invalidatedDestination('signed-out', { pathname: '/login', search: '' }))

    expect(url.pathname).toBe('/login')
    expect(url.searchParams.get('reason')).toBe('signed-out')
    expect(url.searchParams.has('redirect')).toBe(false)
  })

  it.each(['/LOGIN', '/login/', '/Login/'])(
    'treats %s as the login page and keeps its redirect instead of nesting it',
    (pathname) => {
      const url = parse(invalidatedDestination('session-changed', { pathname, search: '?redirect=%2Falerts' }))

      expect(url.pathname).toBe('/login')
      expect(url.searchParams.get('reason')).toBe('session-changed')
      expect(url.searchParams.get('redirect')).toBe('/alerts')
    },
  )
})

describe('createPlatform · renewal wiring (behaviours 5 and 8)', () => {
  const probe = endpoint('GET', '/probe')
  const platforms: ReturnType<typeof createPlatform>[] = []

  afterEach(() => {
    for (const platform of platforms.splice(0)) platform.session.dispose()
  })

  function setup(): { platform: ReturnType<typeof createPlatform>; calls: { refresh: number; probe: string[] } } {
    const platform = createPlatform(new QueryClient(), { channel: null, locks: null })
    platforms.push(platform)
    const calls: { refresh: number; probe: string[] } = { refresh: 0, probe: [] }
    server.use(
      http.get('/api/probe', ({ request }) => {
        const authorization = request.headers.get('Authorization') ?? ''
        calls.probe.push(authorization)
        return authorization === 'Bearer refreshed-token-for-analyst'
          ? HttpResponse.json({ code: 200, message: 'Success', data: 'probed' })
          : HttpResponse.json({ code: 401, message: 'Unauthorized' }, { status: 401 })
      }),
    )
    return { platform, calls }
  }

  it('renews on a 401 through POST /auth/refresh and replays with the new token', async () => {
    const { platform, calls } = setup()
    server.use(
      http.post('/api/auth/refresh', () => {
        calls.refresh += 1
        return respondWith('auth/refresh.ok')
      }),
    )
    platform.session.signIn('expired-token', 7, platform.session.revision())

    await expect(clientOf(platform.transport).send(probe, { parse: (data) => data })).resolves.toBe('probed')

    expect(calls.refresh).toBe(1)
    expect(calls.probe).toEqual(['Bearer expired-token', 'Bearer refreshed-token-for-analyst'])
    expect(platform.session.token()).toBe('refreshed-token-for-analyst')
  })

  it('clears the token on a refused renewal and does not ask again during the cooldown', async () => {
    const { platform, calls } = setup()
    server.use(
      http.post('/api/auth/refresh', () => {
        calls.refresh += 1
        return respondWith('auth/refresh.rejected')
      }),
    )
    platform.session.signIn('expired-token', 7, platform.session.revision())
    const client = clientOf(platform.transport)

    const first: unknown = await client.send(probe, { parse: (data) => data }).catch((error: unknown) => error)
    expect(first).toBeInstanceOf(ApiError)
    expect(first).toMatchObject({ kind: 'unauthorized' })
    expect(platform.session.token()).toBeUndefined()

    const second: unknown = await client.send(probe, { parse: (data) => data }).catch((error: unknown) => error)
    expect(second).toMatchObject({ kind: 'unauthorized' })

    expect(calls.refresh).toBe(1)
  })

  it('cancels the renewal request on the network when the tab signs out mid-renewal', async () => {
    const { platform } = setup()
    let renewalSignal: AbortSignal | undefined
    let release: (() => void) | undefined
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    server.use(
      http.post('/api/auth/refresh', async ({ request }) => {
        renewalSignal = request.signal
        await held
        return respondWith('auth/refresh.ok')
      }),
    )
    platform.session.signIn('expired-token', 7, platform.session.revision())

    const pending = clientOf(platform.transport)
      .send(probe, { parse: (data) => data })
      .catch((error: unknown) => error)
    await vi.waitFor(() => expect(renewalSignal).toBeInstanceOf(AbortSignal))
    platform.session.signOut()

    await vi.waitFor(() => expect(renewalSignal?.aborted).toBe(true))
    expect(platform.session.token()).toBeUndefined()
    release?.()
    expect(await pending).toBeInstanceOf(ApiError)
    expect(platform.session.token()).toBeUndefined()
  })
})

describe('where frontend error reports go', () => {
  it('sends each new report to the configured address as JSON, and nowhere without one', async () => {
    const beacons: { url: string; body: string }[] = []
    vi.stubGlobal('navigator', {
      userAgent: navigator.userAgent,
      sendBeacon: (url: string, body: Blob) => {
        void body.text().then((text) => beacons.push({ url, body: text }))
        return true
      },
    })
    reportErrorsTo(undefined)
    reportFrontendError('route', new Error('nowhere to go'))
    await new Promise((resolve) => setTimeout(resolve, 0))
    expect(beacons).toEqual([])

    reportErrorsTo('https://reports.example.test/frontend')
    reportFrontendError('route', new Error('page failed'))
    await vi.waitFor(() => {
      expect(beacons).toHaveLength(1)
    })
    expect(beacons[0]?.url).toBe('https://reports.example.test/frontend')
    expect(JSON.parse(beacons[0]?.body ?? '{}')).toMatchObject({ scope: 'route', message: 'Error: page failed' })
    reportErrorsTo(undefined)
    vi.unstubAllGlobals()
  })
})
