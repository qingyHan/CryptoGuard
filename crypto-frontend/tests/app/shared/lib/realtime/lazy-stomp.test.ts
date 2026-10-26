import { describe, expect, it, vi } from 'vitest'

import { lazyStompConnections } from '@/shared/lib/realtime'

/** The parts of @stomp/stompjs's Client the connection uses, recorded so the test can play the broker. */
interface FakeClient {
  config: { brokerURL?: string; onConnect?: () => void }
  activated: number
  deactivated: number
  subscribed: string[]
}

const clients = vi.hoisted((): FakeClient[] => [])

vi.mock('@stomp/stompjs', () => ({
  Client: class {
    private readonly state: FakeClient
    constructor(config: FakeClient['config']) {
      this.state = { config, activated: 0, deactivated: 0, subscribed: [] }
      clients.push(this.state)
    }
    activate(): void {
      this.state.activated += 1
    }
    async deactivate(): Promise<void> {
      this.state.deactivated += 1
    }
    subscribe(destination: string): { unsubscribe: () => void } {
      this.state.subscribed.push(destination)
      return { unsubscribe: () => undefined }
    }
  },
}))

const handlers = (): { onConnected: () => void; onClosed: () => void } => ({
  onConnected: vi.fn<() => void>(),
  onClosed: vi.fn<() => void>(),
})

describe('STOMP connections whose code loads with the first connection', () => {
  it('opens the connection once its code arrives, and passes subscriptions and closing on to it', async () => {
    clients.length = 0
    const events = handlers()
    const opened = lazyStompConnections('ws://host/ws/websocket')({ Authorization: 'Bearer t' }, events)
    expect(() => opened.subscribe('/topic/system', vi.fn<(body: string) => void>())).toThrow(
      'before the connection was up',
    )
    await vi.waitFor(() => {
      expect(clients).toHaveLength(1)
    })
    expect(clients[0]).toMatchObject({ config: { brokerURL: 'ws://host/ws/websocket' }, activated: 1 })
    clients[0]?.config.onConnect?.()
    expect(events.onConnected).toHaveBeenCalledTimes(1)

    opened.subscribe('/topic/system', vi.fn<(body: string) => void>())
    expect(clients[0]?.subscribed).toEqual(['/topic/system'])
    opened.close()
    expect(clients[0]?.deactivated).toBe(1)
  })

  it('never opens a connection closed before its code arrived', async () => {
    clients.length = 0
    const opened = lazyStompConnections('ws://host/ws/websocket')({}, handlers())
    opened.close()
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(clients).toEqual([])
  })
})
