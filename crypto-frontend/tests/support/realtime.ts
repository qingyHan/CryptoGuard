import type { OpenConnection } from '@/shared/lib/realtime'
import type { ConnectionHandlers } from '@/shared/lib/realtime/hub'

/**
 * A realtime transport for tests: it never touches the network. The test decides when the
 * connection comes up or drops, and delivers messages to whatever the page subscribed to.
 */
export interface FakeRealtime {
  open: OpenConnection
  /** The Authorization header of the latest connection. */
  lastAuthorization: () => string | undefined
  connect: () => void
  drop: (reason?: Parameters<ConnectionHandlers['onClosed']>[0]) => void
  /** Delivers a JSON message to a destination the page subscribed to; false if nothing listens. */
  deliver: (destination: string, message: unknown) => boolean
  subscribed: () => string[]
}

export function fakeRealtime(): FakeRealtime {
  let handlers: ConnectionHandlers | undefined
  let authorization: string | undefined
  const subscriptions = new Map<string, (body: string) => void>()
  return {
    open: (headers, next) => {
      handlers = next
      authorization = headers['Authorization']
      subscriptions.clear()
      return {
        subscribe: (destination, onBody) => {
          subscriptions.set(destination, onBody)
          return {
            unsubscribe: () => {
              subscriptions.delete(destination)
            },
          }
        },
        close: () => {
          subscriptions.clear()
        },
      }
    },
    lastAuthorization: () => authorization,
    connect: () => {
      handlers?.onConnected()
    },
    drop: (reason = { kind: 'network' }) => {
      subscriptions.clear()
      handlers?.onClosed(reason)
    },
    deliver: (destination, message) => {
      const onBody = subscriptions.get(destination)
      if (onBody === undefined) return false
      onBody(JSON.stringify(message))
      return true
    },
    subscribed: () => [...subscriptions.keys()],
  }
}
