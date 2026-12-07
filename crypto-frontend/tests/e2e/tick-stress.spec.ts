import { expect } from '@playwright/test'

import { frame, serveBroker, type Broker } from './broker'
import { test } from './fixtures'
import { fulfillWith, serveMarket, serveWorkspaceShell } from './samples'

/** The load the market page must take (02 §8): 200 price ticks a second for a minute. */
const TICKS_PER_SECOND = 200
const DURATION_MS = 60_000
/** Ticks go out in bursts this often, as many each time as are due. */
const BURST_MS = 20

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
      const now = Date.now()
      price += Math.sin(sent / 7) * 3
      if (symbol === 'BTC-USDT') lastBtc = price
      const quotedPrice = symbol === 'BTC-USDT' ? price : price / 20
      const body = JSON.stringify({
        stdSymbol: symbol,
        fusedPrice: quotedPrice,
        timestamp: new Date(now).toISOString(),
        generatedAt: now,
        availability: 'AVAILABLE',
        validUntil: now + 120_000,
        sourcePrices: { binance: quotedPrice + 1, okx: quotedPrice - 1 },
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
    longTaskDetails?: { startTime: number; duration: number }[]
    /** The longest interaction (event timing duration, ms) seen since then. */
    slowestInteraction?: number
    interactionDetails?: { name: string; startTime: number; duration: number; interactionId: number }[]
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
    const broker = await serveBroker(page, (destination) => destination.startsWith('/topic/price/'))

    await page.goto('/market?interval=1m')
    const strip = page.getByRole('region', { name: '脉搏条' })
    await expect(strip.getByRole('status')).toHaveText('实时')
    await expect(page.getByRole('figure', { name: 'BTC 1 分钟 K 线' })).toBeVisible()
    await expect.poll(() => broker.subscriptions.size).toBeGreaterThanOrEqual(4)

    const profiler =
      test.info().project.metadata['tickCpuProfile'] === true ? await page.context().newCDPSession(page) : undefined
    let initialMetrics: unknown
    let stream: ReturnType<typeof streamTicks> | undefined
    let primaryFailed = false
    let primaryError: unknown
    const cleanupErrors: unknown[] = []
    try {
      if (profiler !== undefined) {
        await profiler.send('Performance.enable')
        initialMetrics = await profiler.send('Performance.getMetrics')
        await profiler.send('Profiler.enable')
        await profiler.send('Profiler.start')
      }

      // Count from here on: loading the page is not part of the load test.
      const readiness = await page.evaluate(() => {
        // Event timing reports interactions from 16 ms; the DOM typings do not know the option yet.
        const eventTiming: PerformanceObserverInit & { durationThreshold: number } = {
          type: 'event',
          durationThreshold: 16,
        }
        window.longTasks = []
        window.longTaskDetails = []
        window.slowestInteraction = 0
        window.interactionDetails = []
        new PerformanceObserver((list) => {
          for (const entry of list.getEntries()) {
            window.longTasks?.push(entry.duration)
            window.longTaskDetails?.push({ startTime: entry.startTime, duration: entry.duration })
          }
        }).observe({ type: 'longtask' })
        new PerformanceObserver((list) => {
          for (const entry of list.getEntries()) {
            if ('interactionId' in entry && typeof entry.interactionId === 'number' && entry.interactionId > 0) {
              window.slowestInteraction = Math.max(window.slowestInteraction ?? 0, entry.duration)
              window.interactionDetails?.push({
                name: entry.name,
                startTime: entry.startTime,
                duration: entry.duration,
                interactionId: entry.interactionId,
              })
            }
          }
        }).observe(eventTiming)
        return {
          timeOrigin: performance.timeOrigin,
          startedAt: performance.now(),
          mainChartCanvases:
            document.querySelector('figure[aria-label="BTC 1 分钟 K 线"]')?.querySelectorAll('canvas').length ?? 0,
        }
      })

      stream = streamTicks(broker)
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
      stream = undefined

      const measured = await page.evaluate(() => ({
        longTasks: window.longTasks ?? [],
        longTaskDetails: window.longTaskDetails ?? [],
        slowestInteraction: window.slowestInteraction ?? 0,
        interactionDetails: window.interactionDetails ?? [],
        resources: performance.getEntriesByType('resource').map((entry) => ({
          name: entry.name,
          startTime: entry.startTime,
          duration: entry.duration,
        })),
      }))
      await test.info().attach('tick-pressure-diagnostics', {
        body: Buffer.from(JSON.stringify({ readiness, sent, lastBtc, measured }, null, 2)),
        contentType: 'application/json',
      })
      expect(sent).toBeGreaterThanOrEqual(TICKS_PER_SECOND * (DURATION_MS / 1000) * 0.9)
      expect(measured.longTasks).toEqual([])
      expect(measured.slowestInteraction).toBeLessThan(200)
      // The page kept up to the end: it shows the last BTC price sent, not some earlier one.
      expect(lastBtc).toBeDefined()
      const formatted = new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(
        lastBtc ?? 0,
      )
      await expect(strip.getByText(formatted, { exact: true })).toBeVisible()
    } catch (error) {
      primaryFailed = true
      primaryError = error
    } finally {
      stream?.stop()
      if (profiler !== undefined) {
        try {
          const cpu: unknown = await profiler.send('Profiler.stop')
          const finalMetrics: unknown = await profiler.send('Performance.getMetrics')
          await test.info().attach('tick-cpu-profile', {
            body: Buffer.from(JSON.stringify({ cpu, initialMetrics, finalMetrics })),
            contentType: 'application/json',
          })
        } catch (error) {
          cleanupErrors.push(error)
        } finally {
          try {
            await profiler.detach()
          } catch (error) {
            cleanupErrors.push(error)
          }
        }
      }
    }
    if (primaryFailed) {
      if (cleanupErrors.length > 0) {
        test.info().annotations.push({
          type: 'tick-cpu-diagnostics-error',
          description: cleanupErrors
            .map((error) => (error instanceof Error ? error.message : String(error)))
            .join('\n'),
        })
      }
      throw primaryError
    }
    if (cleanupErrors.length > 0)
      throw new AggregateError(cleanupErrors, 'Tick CPU diagnostics could not be collected.')
  })
})
