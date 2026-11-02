import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { createRealtimeHub } from '@/shared/lib/realtime'
import type { ConnectionHandlers, OpenConnection } from '@/shared/lib/realtime/hub'

interface FakeConnection {
  headers: Readonly<Record<string, string>>
  handlers: ConnectionHandlers
  subscriptions: Map<string, (body: string) => void>
  unsubscribed: string[]
  closed: boolean
}

/** A stand-in for the STOMP transport: records what the hub asks for and lets the test answer. */
function fakeTransport(): { open: OpenConnection; opened: FakeConnection[]; last: () => FakeConnection } {
  const opened: FakeConnection[] = []
  const open: OpenConnection = (headers, handlers) => {
    const connection: FakeConnection = { headers, handlers, subscriptions: new Map(), unsubscribed: [], closed: false }
    opened.push(connection)
    return {
      subscribe: (destination, onBody) => {
        connection.subscriptions.set(destination, onBody)
        return {
          unsubscribe: () => {
            connection.subscriptions.delete(destination)
            connection.unsubscribed.push(destination)
          },
        }
      },
      close: () => {
        connection.closed = true
      },
    }
  }
  return {
    open,
    opened,
    last: () => {
      const connection = opened.at(-1)
      if (connection === undefined) throw new Error('no connection was opened')
      return connection
    },
  }
}

type Outcome = 'renewed' | 'rejected' | 'unavailable'

function setup(
  overrides: { token?: () => string | undefined; renew?: () => Promise<Outcome>; now?: () => number } = {},
) {
  const transport = fakeTransport()
  let token: string | undefined = 'token-1'
  const renew = vi.fn<() => Promise<Outcome>>(overrides.renew ?? (async () => 'rejected'))
  const hub = createRealtimeHub({
    open: transport.open,
    token: overrides.token ?? (() => token),
    renew,
    random: () => 0,
    now: overrides.now ?? (() => 1_000),
  })
  return {
    hub,
    transport,
    renew,
    setToken: (next: string | undefined) => {
      token = next
    },
  }
}

beforeEach(() => {
  vi.useFakeTimers()
})
afterEach(() => {
  vi.useRealTimers()
})

describe('realtime hub · connection', () => {
  it('stays idle until started, then connects with the current token [A-R7-02→M69]', async () => {
    const { hub, transport } = setup()
    expect(hub.status()).toBe('idle')
    expect(transport.opened).toHaveLength(0)

    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    expect(hub.status()).toBe('connecting')
    expect(transport.last().headers).toEqual({ Authorization: 'Bearer token-1' })

    transport.last().handlers.onConnected()
    expect(hub.status()).toBe('live')
  })

  it('starts only once', async () => {
    const { hub, transport } = setup()
    hub.start()
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    await vi.advanceTimersByTimeAsync(10)
    expect(transport.opened).toHaveLength(1)
  })

  it('reconnects with backoff after a drop, reading the token again each time, and reports offline after four failures', async () => {
    const { hub, transport, setToken } = setup()
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onConnected()

    setToken('token-2')
    transport.last().handlers.onClosed({ kind: 'network' })
    expect(hub.status()).toBe('reconnecting')
    await vi.advanceTimersByTimeAsync(2_999)
    expect(transport.opened).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(transport.opened).toHaveLength(2)
    expect(transport.last().headers).toEqual({ Authorization: 'Bearer token-2' })
    expect(hub.status()).toBe('reconnecting')

    // 6 s, 12 s, then the fourth failure in a row: offline, still retrying.
    transport.last().handlers.onClosed({ kind: 'network' })
    await vi.advanceTimersByTimeAsync(6_000)
    transport.last().handlers.onClosed({ kind: 'network' })
    await vi.advanceTimersByTimeAsync(12_000)
    transport.last().handlers.onClosed({ kind: 'network' })
    expect(hub.status()).toBe('offline')
    await vi.advanceTimersByTimeAsync(24_000)
    expect(transport.opened).toHaveLength(5)
    expect(hub.status()).toBe('offline')

    // Delays stop growing at 30 s.
    transport.last().handlers.onClosed({ kind: 'network' })
    await vi.advanceTimersByTimeAsync(29_999)
    expect(transport.opened).toHaveLength(5)
    await vi.advanceTimersByTimeAsync(1)
    expect(transport.opened).toHaveLength(6)

    transport.last().handlers.onConnected()
    expect(hub.status()).toBe('live')
  })

  it('stops: closes the connection, cancels a pending retry and ignores late callbacks [A-R7-09→M69]', async () => {
    const { hub, transport } = setup()
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    const first = transport.last()
    first.handlers.onConnected()
    hub.stop()
    expect(first.closed).toBe(true)
    expect(hub.status()).toBe('idle')

    first.handlers.onClosed({ kind: 'network' })
    first.handlers.onConnected()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(hub.status()).toBe('idle')
    expect(transport.opened).toHaveLength(1)

    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(2))
    transport.last().handlers.onClosed({ kind: 'network' })
    hub.stop()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(transport.opened).toHaveLength(2)
  })
})

describe('realtime hub · authentication', () => {
  it('renews the token once when the backend refuses it, then connects with the new one', async () => {
    let token = 'expired'
    const { hub, transport, renew } = setup({
      token: () => token,
      renew: async () => {
        token = 'renewed'
        return 'renewed'
      },
    })
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onClosed({ kind: 'unauthorized' })

    await vi.waitFor(() => expect(transport.opened).toHaveLength(2))
    expect(renew).toHaveBeenCalledOnce()
    expect(transport.last().headers).toEqual({ Authorization: 'Bearer renewed' })
    transport.last().handlers.onConnected()
    expect(hub.status()).toBe('live')
  })

  it('gives up as unauthorized when the renewed token is refused as well, or the renewal is refused', async () => {
    const { hub, transport } = setup({ renew: async () => 'renewed' })
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onClosed({ kind: 'unauthorized' })
    await vi.waitFor(() => expect(transport.opened).toHaveLength(2))
    transport.last().handlers.onClosed({ kind: 'unauthorized' })
    expect(hub.status()).toBe('unauthorized')
    await vi.advanceTimersByTimeAsync(60_000)
    expect(transport.opened).toHaveLength(2)

    const refused = setup({ renew: async () => 'rejected' })
    refused.hub.start()
    await vi.waitFor(() => expect(refused.transport.opened).toHaveLength(1))
    refused.transport.last().handlers.onClosed({ kind: 'unauthorized' })
    await vi.waitFor(() => expect(refused.hub.status()).toBe('unauthorized'))
  })

  it('renews before the first connection when the tab holds no token, and stays unauthorized if refused [A-R7-01→M34]', async () => {
    let token: string | undefined
    const renewing = setup({
      token: () => token,
      renew: async () => {
        token = 'fresh'
        return 'renewed'
      },
    })
    renewing.hub.start()
    await vi.waitFor(() => expect(renewing.transport.opened).toHaveLength(1))
    expect(renewing.transport.last().headers).toEqual({ Authorization: 'Bearer fresh' })

    const failing = setup({ token: () => undefined, renew: async () => 'rejected' })
    failing.hub.start()
    await vi.waitFor(() => expect(failing.hub.status()).toBe('unauthorized'))
    expect(failing.transport.opened).toHaveLength(0)
  })

  it('keeps retrying when the renewal could not reach the backend, and connects once it can', async () => {
    let token = 'expired'
    let reachable = false
    const { hub, transport, renew } = setup({
      token: () => token,
      renew: async () => {
        if (!reachable) return 'unavailable'
        token = 'renewed'
        return 'renewed'
      },
    })
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onClosed({ kind: 'unauthorized' })

    await vi.waitFor(() => expect(hub.status()).toBe('reconnecting'))
    await vi.advanceTimersByTimeAsync(3_000)
    expect(transport.opened).toHaveLength(2)
    expect(transport.last().headers).toEqual({ Authorization: 'Bearer expired' })

    // The network is back: the old token is refused again, and this time the renewal goes through.
    reachable = true
    transport.last().handlers.onClosed({ kind: 'unauthorized' })
    await vi.waitFor(() => expect(transport.opened).toHaveLength(3))
    expect(transport.last().headers).toEqual({ Authorization: 'Bearer renewed' })
    transport.last().handlers.onConnected()
    expect(hub.status()).toBe('live')
    expect(renew).toHaveBeenCalledTimes(2)
  })

  it('keeps retrying a first connection whose renewal could not reach the backend', async () => {
    let token: string | undefined
    let reachable = false
    const { hub, transport } = setup({
      token: () => token,
      renew: async () => {
        if (!reachable) return 'unavailable'
        token = 'fresh'
        return 'renewed'
      },
    })
    hub.start()
    await vi.waitFor(() => expect(hub.status()).toBe('reconnecting'))
    expect(transport.opened).toHaveLength(0)

    reachable = true
    await vi.advanceTimersByTimeAsync(3_000)
    expect(transport.opened).toHaveLength(1)
    expect(transport.last().headers).toEqual({ Authorization: 'Bearer fresh' })
  })
})

describe('realtime hub · subscriptions', () => {
  it('subscribes once per destination however many subscribe, and unsubscribes with the last [A-R7-03→M69]', async () => {
    const { hub, transport } = setup()
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onConnected()

    const first = vi.fn<(message: unknown) => void>()
    const second = vi.fn<(message: unknown) => void>()
    const stopFirst = hub.subscribe('/topic/price/BTC-USDT', first)
    const stopSecond = hub.subscribe('/topic/price/BTC-USDT', second)
    expect([...transport.last().subscriptions.keys()]).toEqual(['/topic/price/BTC-USDT'])

    transport.last().subscriptions.get('/topic/price/BTC-USDT')?.('{"price":67412.5}')
    expect(first).toHaveBeenCalledWith({ price: 67412.5 })
    expect(second).toHaveBeenCalledWith({ price: 67412.5 })
    expect(hub.lastMessageAt()).toBe(1_000)

    stopFirst()
    stopFirst()
    expect(transport.last().unsubscribed).toEqual([])
    stopSecond()
    expect(transport.last().unsubscribed).toEqual(['/topic/price/BTC-USDT'])
  })

  it('moves the last-message time on at most once a second, so a busy feed does not re-render its readers', async () => {
    let clock = 1_000
    const { hub, transport } = setup({ now: () => clock })
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onConnected()
    const onMessage = vi.fn<(message: unknown) => void>()
    hub.subscribe('/topic/price/BTC-USDT', onMessage)
    const changes = vi.fn<() => void>()
    hub.onChange(changes)
    const push = transport.last().subscriptions.get('/topic/price/BTC-USDT')

    push?.('{"price":1}')
    clock += 400
    push?.('{"price":2}')
    clock += 599
    push?.('{"price":3}')
    expect(hub.lastMessageAt()).toBe(1_000)
    expect(changes).toHaveBeenCalledTimes(1)

    clock += 1
    push?.('{"price":4}')
    expect(hub.lastMessageAt()).toBe(2_000)
    expect(changes).toHaveBeenCalledTimes(2)
    expect(onMessage).toHaveBeenCalledTimes(4)
  })

  it('subscribes what was asked for before the connection came up, and again after every reconnect', async () => {
    const { hub, transport } = setup()
    const onMessage = vi.fn<(message: unknown) => void>()
    hub.subscribe('/topic/alerts', onMessage)
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    expect(transport.last().subscriptions.size).toBe(0)
    transport.last().handlers.onConnected()
    expect([...transport.last().subscriptions.keys()]).toEqual(['/topic/alerts'])

    transport.last().handlers.onClosed({ kind: 'network' })
    await vi.advanceTimersByTimeAsync(3_000)
    transport.last().handlers.onConnected()
    expect([...transport.last().subscriptions.keys()]).toEqual(['/topic/alerts'])
    transport.last().subscriptions.get('/topic/alerts')?.('{"id":1}')
    expect(onMessage).toHaveBeenCalledWith({ id: 1 })
  })

  it('sets aside a destination the backend refused, so the reconnect does not repeat the refusal', async () => {
    const { hub, transport } = setup()
    const changes = vi.fn<() => void>()
    hub.onChange(changes)
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onConnected()
    hub.subscribe('/topic/tenant/9/alerts', () => undefined)
    hub.subscribe('/topic/alerts', () => undefined)

    transport.last().handlers.onClosed({ kind: 'refused', destination: '/topic/tenant/9/alerts' })
    expect(hub.refused()).toEqual(['/topic/tenant/9/alerts'])
    await vi.advanceTimersByTimeAsync(3_000)
    transport.last().handlers.onConnected()
    expect([...transport.last().subscriptions.keys()]).toEqual(['/topic/alerts'])
    expect(changes).toHaveBeenCalled()
  })

  it('treats a refusal that names no destination as a dropped connection', async () => {
    const { hub, transport } = setup()
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onClosed({ kind: 'refused', destination: undefined })
    expect(hub.refused()).toEqual([])
    expect(hub.status()).toBe('reconnecting')
  })

  it('ignores a body that is not JSON, and keeps calling the other handlers when one throws [A-R7-05]', async () => {
    const { hub, transport } = setup()
    hub.start()
    await vi.waitFor(() => expect(transport.opened).toHaveLength(1))
    transport.last().handlers.onConnected()
    const failing = vi.fn<(message: unknown) => void>(() => {
      throw new Error('handler failed')
    })
    const working = vi.fn<(message: unknown) => void>()
    hub.subscribe('/topic/system', failing)
    hub.subscribe('/topic/system', working)
    // The failing handler's error goes to the page's error event (reportError), not to the other handlers.
    const thrown: unknown[] = []
    const capture = (event: ErrorEvent): void => {
      event.preventDefault()
      thrown.push(event.error)
    }
    window.addEventListener('error', capture)

    transport.last().subscriptions.get('/topic/system')?.('not json')
    expect(working).not.toHaveBeenCalled()
    expect(hub.lastMessageAt()).toBeUndefined()

    transport.last().subscriptions.get('/topic/system')?.('{"ok":true}')
    expect(working).toHaveBeenCalledWith({ ok: true })
    await vi.waitFor(() => expect(thrown).toHaveLength(1))
    expect(thrown[0]).toEqual(new Error('handler failed'))
    window.removeEventListener('error', capture)
  })

  it('stops telling a listener about changes once it unsubscribes', async () => {
    const { hub } = setup()
    const listener = vi.fn<() => void>()
    const stop = hub.onChange(listener)
    stop()
    hub.start()
    await vi.waitFor(() => expect(hub.status()).toBe('connecting'))
    expect(listener).not.toHaveBeenCalled()
  })
})
