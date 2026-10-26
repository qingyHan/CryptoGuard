import { beforeEach, describe, expect, it, vi } from 'vitest'

import type { CloseReason } from '@/shared/lib/realtime/hub'
import { classifyStompError, stompConnections } from '@/shared/lib/realtime/stomp-connection'

/** The parts of @stomp/stompjs's Client the adapter uses, recorded so the test can play the broker. */
interface FakeClientState {
  config: {
    brokerURL?: string
    connectHeaders?: Record<string, string>
    reconnectDelay?: number
    onConnect?: () => void
    onStompError?: (frame: { headers: Record<string, string>; body: string }) => void
    onWebSocketClose?: () => void
  }
  activated: number
  deactivated: number
  subscribed: { destination: string; callback: (message: { body: string }) => void; unsubscribed: boolean }[]
}

const clients: FakeClientState[] = []

vi.mock('@stomp/stompjs', () => ({
  Client: class {
    private readonly state: FakeClientState
    constructor(config: FakeClientState['config']) {
      this.state = { config, activated: 0, deactivated: 0, subscribed: [] }
      clients.push(this.state)
    }
    activate(): void {
      this.state.activated += 1
    }
    async deactivate(): Promise<void> {
      this.state.deactivated += 1
    }
    subscribe(destination: string, callback: (message: { body: string }) => void): { unsubscribe: () => void } {
      const entry = { destination, callback, unsubscribed: false }
      this.state.subscribed.push(entry)
      return {
        unsubscribe: () => {
          entry.unsubscribed = true
        },
      }
    }
  },
}))

function lastClient(): FakeClientState {
  const client = clients.at(-1)
  if (client === undefined) throw new Error('no client was created')
  return client
}

/** The adapter loads the STOMP client with the first connection; waits for that client to exist. */
async function loadedClient(count: number): Promise<FakeClientState> {
  await vi.waitFor(() => {
    expect(clients).toHaveLength(count)
  })
  return lastClient()
}

beforeEach(() => {
  clients.length = 0
})

describe('classifyStompError', () => {
  it('reads the backend’s refusal messages', () => {
    expect(classifyStompError('Subscription not permitted: /topic/tenant/9/alerts')).toEqual({
      kind: 'refused',
      destination: '/topic/tenant/9/alerts',
    })
    expect(classifyStompError('Invalid JWT token')).toEqual({ kind: 'unauthorized' })
    expect(classifyStompError('WebSocket connection requires JWT authentication')).toEqual({ kind: 'unauthorized' })
    expect(classifyStompError('Broker unavailable')).toEqual({ kind: 'network' })
  })
})

describe('stompConnections', () => {
  it('connects to the native WebSocket address with the token, leaving reconnection to the hub [A-R7-02→M69]', async () => {
    const onConnected = vi.fn<() => void>()
    stompConnections('ws://localhost/ws/websocket')(
      { Authorization: 'Bearer t' },
      { onConnected, onClosed: vi.fn<(reason: CloseReason) => void>() },
    )

    const client = await loadedClient(1)
    expect(client.activated).toBe(1)
    expect(client.config.brokerURL).toBe('ws://localhost/ws/websocket')
    expect(client.config.connectHeaders).toEqual({ Authorization: 'Bearer t' })
    expect(client.config.reconnectDelay).toBe(0)
    client.config.onConnect?.()
    expect(onConnected).toHaveBeenCalledOnce()
  })

  it('reports why the socket closed: the ERROR frame before it, or a plain drop', async () => {
    const onClosed = vi.fn<(reason: CloseReason) => void>()
    stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed })
    const refused = await loadedClient(1)
    refused.config.onStompError?.({ headers: { message: 'Subscription not permitted: /topic/admin/x' }, body: '' })
    refused.config.onWebSocketClose?.()
    expect(onClosed).toHaveBeenLastCalledWith({ kind: 'refused', destination: '/topic/admin/x' })

    stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed })
    const unauthorized = await loadedClient(2)
    unauthorized.config.onStompError?.({ headers: {}, body: 'Invalid JWT token' })
    unauthorized.config.onWebSocketClose?.()
    expect(onClosed).toHaveBeenLastCalledWith({ kind: 'unauthorized' })

    stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed })
    ;(await loadedClient(3)).config.onWebSocketClose?.()
    expect(onClosed).toHaveBeenLastCalledWith({ kind: 'network' })
  })

  it('passes message bodies through, unsubscribes, and closing is not reported as a drop', async () => {
    const onClosed = vi.fn<(reason: CloseReason) => void>()
    const connection = stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed })
    const client = await loadedClient(1)
    const onBody = vi.fn<(body: string) => void>()
    const subscription = connection.subscribe('/topic/system', onBody)

    client.subscribed[0]?.callback({ body: '{"a":1}' })
    expect(onBody).toHaveBeenCalledWith('{"a":1}')
    subscription.unsubscribe()
    expect(client.subscribed[0]?.unsubscribed).toBe(true)

    connection.close()
    client.config.onWebSocketClose?.()
    expect(client.deactivated).toBe(1)
    expect(onClosed).not.toHaveBeenCalled()
  })

  it('refuses a subscription before the connection is up', () => {
    const connection = stompConnections('ws://x')(
      {},
      { onConnected: vi.fn<() => void>(), onClosed: vi.fn<(reason: CloseReason) => void>() },
    )
    expect(() => connection.subscribe('/topic/system', vi.fn<(body: string) => void>())).toThrow(
      /before the connection was up/,
    )
  })

  it('never opens a client when closed while the STOMP client is still loading', async () => {
    const onClosed = vi.fn<(reason: CloseReason) => void>()
    stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed }).close()
    const second = stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed })
    await loadedClient(1)
    second.close()
    expect(clients).toHaveLength(1)
    expect(onClosed).not.toHaveBeenCalled()
  })
})
