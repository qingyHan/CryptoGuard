import type { OpenConnection } from './hub'

/**
 * STOMP connections whose code loads with the first connection, so the entry every first screen loads
 * (the sign-in page included) does not carry it. A connection closed before its code arrived is never
 * opened; one whose code cannot load closes as a network failure, and the hub retries it.
 */
export function lazyStompConnections(
  url: string,
  // Fetches the connection code; the composition root uses the default, its chunk in the build.
  load: () => Promise<{ stompConnections: (url: string) => OpenConnection }> = () => import('./stomp-connection'),
): OpenConnection {
  return (headers, handlers) => {
    let connection: ReturnType<OpenConnection> | undefined
    let closed = false
    load()
      .then(({ stompConnections }) => {
        if (!closed) connection = stompConnections(url)(headers, handlers)
        return undefined
      })
      .catch(() => {
        if (!closed) handlers.onClosed({ kind: 'network' })
      })
    return {
      subscribe: (destination, onBody) => {
        // The hub subscribes only after `onConnected`, which only the loaded connection reports.
        if (connection === undefined) throw new Error(`Subscribed to ${destination} before the connection was up.`)
        return connection.subscribe(destination, onBody)
      },
      close: () => {
        closed = true
        connection?.close()
      },
    }
  }
}
