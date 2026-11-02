import type * as Stomp from '@stomp/stompjs'

import type { CloseReason, OpenConnection } from './hub'

/**
 * What the backend's STOMP ERROR frame means for the hub. Its messages (WebSocketConfig) name a
 * refused subscription as `Subscription not permitted: <destination>` and a refused CONNECT as an
 * invalid or missing JWT.
 */
export function classifyStompError(message: string): CloseReason {
  const refused = /Subscription not permitted:\s*(\S+)/.exec(message)
  if (refused !== null) return { kind: 'refused', destination: refused[1] }
  if (/JWT|authenticat|unauthori[sz]ed/i.test(message)) return { kind: 'unauthorized' }
  return { kind: 'network' }
}

let loading: Promise<typeof Stomp> | undefined

/** Loads the STOMP client once for every connection; a failed load is forgotten so the next attempt retries it. */
function loadStomp(): Promise<typeof Stomp> {
  loading ??= import('@stomp/stompjs').catch((error: unknown) => {
    loading = undefined
    throw error
  })
  return loading
}

/**
 * Connections over the native WebSocket transport of the backend's SockJS endpoint (`/ws/websocket`),
 * without the unmaintained sockjs-client. The STOMP client is loaded with the first connection, so it
 * stays out of every page's first screen. Reconnection belongs to the hub, so the client's own
 * automatic reconnect is off. The hub subscribes only after `onConnected`, by which time the client
 * exists.
 */
export function stompConnections(url: string): OpenConnection {
  return (headers, handlers) => {
    let client: Stomp.Client | undefined
    let reason: CloseReason | undefined
    let closing = false

    const start = async (): Promise<void> => {
      let stomp: typeof Stomp
      try {
        stomp = await loadStomp()
      } catch {
        if (!closing) handlers.onClosed({ kind: 'network' })
        return
      }
      if (closing) return
      client = new stomp.Client({
        brokerURL: url,
        connectHeaders: { ...headers },
        reconnectDelay: 0,
        connectionTimeout: 10_000,
        heartbeatIncoming: 10_000,
        heartbeatOutgoing: 10_000,
        onConnect: () => {
          handlers.onConnected()
        },
        onStompError: (frame) => {
          reason = classifyStompError(`${frame.headers['message'] ?? ''} ${frame.body}`)
        },
        onWebSocketClose: () => {
          if (!closing) handlers.onClosed(reason ?? { kind: 'network' })
        },
      })
      client.activate()
    }
    void start()

    return {
      subscribe: (destination, onBody) => {
        if (client === undefined) throw new Error(`Subscribed to ${destination} before the connection was up.`)
        const subscription = client.subscribe(destination, (message) => {
          onBody(message.body)
        })
        return {
          unsubscribe: () => {
            subscription.unsubscribe()
          },
        }
      },
      close: () => {
        closing = true
        void client?.deactivate()
      },
    }
  }
}
