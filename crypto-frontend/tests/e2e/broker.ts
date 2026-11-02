import type { Page, WebSocketRoute } from '@playwright/test'

const STOMP_END = '\u0000'

/** A STOMP frame as the broker writes it. */
export const frame = (command: string, headers: Record<string, string>, body = ''): string =>
  `${command}\n${Object.entries(headers)
    .map(([name, value]) => `${name}:${value}`)
    .join('\n')}\n\n${body}${STOMP_END}`

export interface Broker {
  /** Subscription id by destination, for the destinations the broker was asked to record. */
  subscriptions: Map<string, string>
  socket: WebSocketRoute | undefined
}

/**
 * A minimal STOMP broker for the page's realtime link: it accepts the connection, records the
 * subscriptions to the destinations `records` accepts, and lets the test push messages to them.
 */
export async function serveBroker(page: Page, records: (destination: string) => boolean): Promise<Broker> {
  const broker: Broker = { subscriptions: new Map(), socket: undefined }
  await page.routeWebSocket('**/ws/websocket', (socket) => {
    broker.socket = socket
    socket.onMessage((message) => {
      const text = typeof message === 'string' ? message : message.toString()
      for (const raw of text.split(STOMP_END)) {
        const [head = ''] = raw.split('\n\n')
        const [command, ...lines] = head.trim().split('\n')
        const headers = new Map(
          lines.map((line) => {
            const at = line.indexOf(':')
            return [line.slice(0, at), line.slice(at + 1)] as const
          }),
        )
        if (command === 'CONNECT' || command === 'STOMP') {
          socket.send(frame('CONNECTED', { version: '1.2', 'heart-beat': '0,0' }))
        } else if (command === 'SUBSCRIBE') {
          const destination = headers.get('destination')
          const id = headers.get('id')
          if (destination !== undefined && records(destination) && id !== undefined) {
            broker.subscriptions.set(destination, id)
          }
        } else if (command === 'UNSUBSCRIBE') {
          const id = headers.get('id')
          for (const [destination, subscription] of broker.subscriptions) {
            if (subscription === id) broker.subscriptions.delete(destination)
          }
        }
      }
    })
  })
  return broker
}

/** Sends a JSON message to a destination the page subscribed to; false when it has not. */
export function publish(broker: Broker, destination: string, message: unknown, id: string): boolean {
  const subscription = broker.subscriptions.get(destination)
  if (broker.socket === undefined || subscription === undefined) return false
  broker.socket.send(
    frame(
      'MESSAGE',
      { destination, subscription, 'message-id': id, 'content-type': 'application/json' },
      JSON.stringify(message),
    ),
  )
  return true
}
