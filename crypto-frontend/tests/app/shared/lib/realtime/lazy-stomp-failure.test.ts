import { describe, expect, it, vi } from 'vitest'

import { lazyStompConnections } from '@/shared/lib/realtime'

/** The connection code cannot be fetched: the network went while its chunk was loading. */
const unreachable = (): Promise<never> => Promise.reject(new TypeError('Failed to fetch dynamically imported module'))

describe('a STOMP connection whose code does not load', () => {
  it('closes as a network failure, for the hub to retry', async () => {
    const onClosed = vi.fn<(reason: { kind: string }) => void>()
    lazyStompConnections('ws://host/ws/websocket', unreachable)({}, { onConnected: vi.fn<() => void>(), onClosed })
    await vi.waitFor(() => {
      expect(onClosed).toHaveBeenCalledWith({ kind: 'network' })
    })
  })

  it('says nothing for a connection closed while its code was loading', async () => {
    const onClosed = vi.fn<(reason: { kind: string }) => void>()
    lazyStompConnections('ws://host/ws/websocket', unreachable)(
      {},
      { onConnected: vi.fn<() => void>(), onClosed },
    ).close()
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(onClosed).not.toHaveBeenCalled()
  })
})
