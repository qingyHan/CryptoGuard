import 'vitest-canvas-mock'
import { act, screen, within } from '@testing-library/react'
import { http } from 'msw'
import { afterEach, beforeAll, describe, expect, it } from 'vitest'

import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { fakeRealtime } from '@test/realtime'
import { watchComponentRuns } from '@test/react-commits'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/app/shell/AccountMenu'), import('@/pages/market')])
}, 30_000)

function serveMarket(): void {
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.get('/api/monitor/overview', () => respondWith('monitor/overview.ok')),
    http.get('/api/monitor/sources', () => respondWith('monitor/sources.healthy')),
    http.get('/api/market/price', ({ request }) =>
      respondWith(
        new URL(request.url).searchParams.get('symbol') === 'ETH-USDT' ? 'market/price.eth' : 'market/price.btc',
      ),
    ),
    http.get('/api/market/list', () => respondWith('market/list.ok')),
    http.get('/api/user/symbols', () => respondWith('user/symbols.ok')),
    http.get('/api/user/preferences/symbols/quote-currencies', () => respondWith('user/quote-currencies.ok')),
    http.get('/api/market/kline', () => respondWith('market/kline.btc')),
    http.get('/api/analysis/model/signals', () => respondWith('analysis/signals.1m')),
    http.get('/api/analysis/levels/:symbol', () => respondWith('analysis/levels.ok')),
    http.get('/api/market/funding-rates/:symbol', () => respondWith('market/funding.observed')),
  )
}

const runs = watchComponentRuns()
afterEach(() => {
  runs.stop()
})

describe('a price tick on the market page', () => {
  it('re-renders the parts that show that price, never the page, the shell or the sidebar', async () => {
    serveMarket()
    const realtime = fakeRealtime()
    await renderRoute({ history: ['/market'], platform: { realtime: realtime.open } })
    await screen.findByRole('heading', { name: '行情中心', level: 1 })
    act(() => {
      realtime.connect()
    })
    const watchlist = screen.getByRole('navigation', { name: /^自选/ })
    await within(watchlist).findAllByText(/USDT$/)
    // Let the page settle: reads land, the link comes up.
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 500))
    })

    runs.mark()
    const prices = Array.from({ length: 20 }, (_, index) => 3480 + index * 1.25)
    for (const price of prices) {
      act(() => {
        realtime.deliver('/topic/price/ETH-USDT', {
          stdSymbol: 'ETH-USDT',
          fusedPrice: price,
          timestamp: '2026-10-18T02:06:00Z',
        })
      })
    }
    expect(await within(watchlist).findByText('3,503.75 USDT')).toBeInTheDocument()

    const ran = runs.since()
    // Something did draw the new price…
    expect(ran.length).toBeGreaterThan(0)
    // …but not the page, the shell or the sidebar.
    for (const component of ['MarketPage', 'WorkspaceShell', 'Sidebar']) expect(ran).not.toContain(component)
    // The strip shows when the last message came, noted at most once a second (the first message and
    // the end of the second): twenty ticks, at most two runs.
    expect(ran.filter((component) => component === 'PulseStrip').length).toBeLessThanOrEqual(2)
  })
})
