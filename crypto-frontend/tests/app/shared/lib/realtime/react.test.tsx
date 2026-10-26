import { act, render, renderHook, screen } from '@testing-library/react'
import type { ReactNode } from 'react'
import { describe, expect, it, vi } from 'vitest'

import {
  createRealtimeHub,
  RealtimeProvider,
  useRealtimeHub,
  useRealtimeStatus,
  useRealtimeTopic,
  type RealtimeHub,
} from '@/shared/lib/realtime'
import type { ConnectionHandlers } from '@/shared/lib/realtime/hub'

/** A hub over a transport that only records its handlers and subscriptions. */
function hubWithTransport(): {
  hub: RealtimeHub
  handlers: () => ConnectionHandlers
  deliver: (destination: string, body: string) => void
  subscribed: () => string[]
} {
  let handlers: ConnectionHandlers | undefined
  const subscriptions = new Map<string, (body: string) => void>()
  const hub = createRealtimeHub({
    open: (_headers, next) => {
      handlers = next
      return {
        subscribe: (destination, onBody) => {
          subscriptions.set(destination, onBody)
          return {
            unsubscribe: () => {
              subscriptions.delete(destination)
            },
          }
        },
        close: () => undefined,
      }
    },
    token: () => 't',
    renew: async () => 'rejected',
    now: () => 5_000,
  })
  return {
    hub,
    handlers: () => {
      if (handlers === undefined) throw new Error('not connected yet')
      return handlers
    },
    deliver: (destination, body) => {
      subscriptions.get(destination)?.(body)
    },
    subscribed: () => [...subscriptions.keys()],
  }
}

describe('useRealtimeStatus', () => {
  it('re-renders with the link state and the time of the last message [A-R7-04→M69]', async () => {
    const { hub, handlers, deliver } = hubWithTransport()
    const { result } = renderHook(() => useRealtimeStatus(hub))
    expect(result.current).toEqual({ status: 'idle', lastMessageAt: undefined })

    act(() => {
      hub.start()
    })
    await vi.waitFor(() => expect(result.current.status).toBe('connecting'))
    act(() => {
      handlers().onConnected()
    })
    expect(result.current.status).toBe('live')

    hub.subscribe('/topic/system', () => undefined)
    act(() => {
      deliver('/topic/system', '{}')
    })
    expect(result.current.lastMessageAt).toBe(5_000)
  })
})

function Listener({ hub, destination }: { hub: RealtimeHub; destination: string | undefined }): React.JSX.Element {
  const onMessage = vi.fn<(message: unknown) => void>()
  useRealtimeTopic(hub, destination, onMessage)
  return <p>{destination ?? 'none'}</p>
}

describe('useRealtimeTopic', () => {
  it('subscribes while mounted, follows a new destination, and lets go on unmount', async () => {
    const { hub, handlers, subscribed } = hubWithTransport()
    hub.start()
    await vi.waitFor(() => {
      handlers()
    })
    handlers().onConnected()

    const { rerender, unmount } = render(<Listener hub={hub} destination="/topic/price/BTC-USDT" />)
    expect(subscribed()).toEqual(['/topic/price/BTC-USDT'])

    rerender(<Listener hub={hub} destination="/topic/price/ETH-USDT" />)
    expect(subscribed()).toEqual(['/topic/price/ETH-USDT'])

    rerender(<Listener hub={hub} destination={undefined} />)
    expect(screen.getByText('none')).toBeInTheDocument()
    expect(subscribed()).toEqual([])

    rerender(<Listener hub={hub} destination="/topic/system" />)
    unmount()
    expect(subscribed()).toEqual([])
  })

  it('hands each message to the latest handler', async () => {
    const { hub, handlers, deliver } = hubWithTransport()
    hub.start()
    await vi.waitFor(() => {
      handlers()
    })
    handlers().onConnected()
    const first = vi.fn<(message: unknown) => void>()
    const second = vi.fn<(message: unknown) => void>()
    const { rerender } = renderHook(
      ({ onMessage }) => {
        useRealtimeTopic(hub, '/topic/alerts', onMessage)
      },
      { initialProps: { onMessage: first } },
    )
    rerender({ onMessage: second })

    act(() => {
      deliver('/topic/alerts', '{"id":3}')
    })
    expect(first).not.toHaveBeenCalled()
    expect(second).toHaveBeenCalledWith({ id: 3 })
  })
})

describe('useRealtimeHub', () => {
  it('returns the hub the workspace provides', () => {
    const { hub } = hubWithTransport()
    const wrapper = ({ children }: { children: ReactNode }): ReactNode => (
      <RealtimeProvider value={hub}>{children}</RealtimeProvider>
    )
    const { result } = renderHook(() => useRealtimeHub(), { wrapper })

    expect(result.current).toBe(hub)
  })

  it('names the missing provider when used outside one', () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    expect(() => renderHook(() => useRealtimeHub())).toThrow(/needs a RealtimeProvider/)
    vi.restoreAllMocks()
  })
})
