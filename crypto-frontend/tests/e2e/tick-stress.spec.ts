import type { Page, WebSocketRoute } from '@playwright/test'
import { expect } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveMarket, serveWorkspaceShell } from './samples'

/** The load the market page must take (02 §8): 200 price ticks a second for a minute. */
const TICKS_PER_SECOND = 200
const DURATION_MS = 60_000
/** Ticks go out in bursts this often, as many each time as are due. */
const BURST_MS = 20

const STOMP_END = '\u0000'

/** A STOMP frame as the broker writes it. */
const frame = (command: string, headers: Record<string, string>, body = ''): string =>
  `${command}\n${Object.entries(headers)
    .map(([name, value]) => `${name}:${value}`)
    .join('\n')}\n\n${body}${STOMP_END}`

interface Broker {
  /** Subscription id by price topic, as the page subscribed. */
  subscriptions: Map<string, string>
  socket: WebSocketRoute | undefined
}

/**
 * A minimal STOMP broker for the page's realtime link: it accepts the connection, records the price
 * subscriptions and lets the test push messages to them.
 */
async function serveBroker(page: Page): Promise<Broker> {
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
          if (destination?.startsWith('/topic/price/') === true && id !== undefined) {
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

/**
 * Starts pushing ticks to every subscribed price topic at the target rate, catching up by elapsed time
 * so timer drift on a busy machine does not lower the load; returns how to stop and how many went out.
 */
function streamTicks(broker: Broker): { stop: () => { sent: number; lastBtc: number | undefined } } {
  let sent = 0
  let price = 67_400
  let lastBtc: number | undefined
  const started = Date.now()
  const timer = setInterval(() => {
    const topics = [...broker.subscriptions]
    if (broker.socket === undefined || topics.length === 0) return
    const due = Math.floor(((Date.now() - started) * TICKS_PER_SECOND) / 1000)
    while (sent < due) {
      const [destination, subscription] = topics[sent % topics.length] ?? []
      if (destination === undefined || subscription === undefined) return
      const symbol = destination.slice('/topic/price/'.length)
      price += Math.sin(sent / 7) * 3
      if (symbol === 'BTC-USDT') lastBtc = price
      const body = JSON.stringify({
        stdSymbol: symbol,
        fusedPrice: symbol === 'BTC-USDT' ? price : price / 20,
        timestamp: new Date(Date.now()).toISOString(),
        sourcePrices: { binance: price + 1, okx: price - 1 },
        sourceTrust: { binance: 1, okx: 0.9 },
      })
      broker.socket.send(
        frame(
          'MESSAGE',
          { destination, subscription, 'message-id': String(sent), 'content-type': 'application/json' },
          body,
        ),
      )
      sent += 1
    }
  }, BURST_MS)
  return {
    stop: () => {
      clearInterval(timer)
      return { sent, lastBtc }
    },
  }
}

declare global {
  interface Window {
    /** Main-thread tasks over 50 ms seen since the page asked to start counting. */
    longTasks?: number[]
    /** The longest interaction (event timing duration, ms) seen since then. */
    slowestInteraction?: number
  }
}

test.describe('tick stress', () => {
  test('the market page takes 200 ticks a second for a minute without a long task, and answers in under 200 ms', async ({
    page,
  }) => {
    test.setTimeout(DURATION_MS + 60_000)
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await serveMarket(page)
    const broker = await serveBroker(page)

    await page.goto('/market?interval=1m')
    const strip = page.getByRole('region', { name: '脉搏条' })
    await expect(strip.getByRole('status')).toHaveText('实时')
    await expect(page.getByRole('figure', { name: 'BTC 1 分钟 K 线' })).toBeVisible()
    await expect.poll(() => broker.subscriptions.size).toBeGreaterThanOrEqual(4)

    // Count from here on: loading the page is not part of the load test.
    await page.evaluate(() => {
      // Event timing reports interactions from 16 ms; the DOM typings do not know the option yet.
      const eventTiming: PerformanceObserverInit & { durationThreshold: number } = {
        type: 'event',
        durationThreshold: 16,
      }
      window.longTasks = []
      window.slowestInteraction = 0
      new PerformanceObserver((list) => {
        for (const entry of list.getEntries()) window.longTasks?.push(entry.duration)
      }).observe({ type: 'longtask' })
      new PerformanceObserver((list) => {
        for (const entry of list.getEntries()) {
          if ('interactionId' in entry && typeof entry.interactionId === 'number' && entry.interactionId > 0) {
            window.slowestInteraction = Math.max(window.slowestInteraction ?? 0, entry.duration)
          }
        }
      }).observe(eventTiming)
    })

    const stream = streamTicks(broker)
    const list = page.getByRole('navigation', { name: /^自选/ })
    const chart = page.getByRole('region', { name: 'K 线' })
    // Someone works the page while the ticks pour in, one action every four seconds.
    const steps = [
      () => list.getByRole('button', { name: /ETH/ }).click(),
      () => chart.getByText('5 分钟', { exact: true }).click(),
      () => list.getByRole('button', { name: /BTC/ }).click(),
      () => chart.getByRole('switch', { name: /^信号/ }).click(),
      () => chart.getByText('1 分钟', { exact: true }).click(),
      () => chart.getByRole('switch', { name: /^信号/ }).click(),
    ]
    await Array.from({ length: DURATION_MS / 4_000 }).reduce<Promise<void>>(async (previous, _, index) => {
      await previous
      await steps[index % steps.length]?.()
      await page.waitForTimeout(4_000)
    }, Promise.resolve())
    const { sent, lastBtc } = stream.stop()

    const measured = await page.evaluate(() => ({
      longTasks: window.longTasks ?? [],
      slowestInteraction: window.slowestInteraction ?? 0,
    }))
    expect(sent).toBeGreaterThanOrEqual(TICKS_PER_SECOND * (DURATION_MS / 1000) * 0.9)
    expect(measured.longTasks).toEqual([])
    expect(measured.slowestInteraction).toBeLessThan(200)
    // The page kept up to the end: it shows the last BTC price sent, not some earlier one.
    expect(lastBtc).toBeDefined()
    const formatted = new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(
      lastBtc ?? 0,
    )
    await expect(strip.getByText(formatted, { exact: true })).toBeVisible()
  })
})
