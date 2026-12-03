import { act, screen, within } from '@testing-library/react'
import { http } from 'msw'
import { afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest'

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

describe('a price tick on the market page', () => {
  let runs: ReturnType<typeof watchComponentRuns>
  beforeEach(() => {
    runs = watchComponentRuns()
  })
  afterEach(() => {
    runs.stop()
  })

  it.each([
    { symbol: 'BTC-USDT', startPrice: 67_430, region: /BTC.*USDT/, role: 'region', shownPrice: '67,453.75' },
    { symbol: 'ETH-USDT', startPrice: 3480, region: /^自选/, role: 'navigation', shownPrice: '3,503.75 USDT' },
  ])(
    'updates the $symbol price without running the page, shell or sidebar',
    async ({ symbol, startPrice, region, role, shownPrice }) => {
      serveMarket()
      const realtime = fakeRealtime()
      await renderRoute({ history: ['/market?symbol=BTC-USDT'], platform: { realtime: realtime.open } })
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
      const prices = Array.from({ length: 20 }, (_, index) => startPrice + index * 1.25)
      const now = Date.now()
      for (const price of prices) {
        act(() => {
          realtime.deliver(`/topic/price/${symbol}`, {
            stdSymbol: symbol,
            fusedPrice: price,
            timestamp: new Date(now).toISOString(),
            generatedAt: now,
            validUntil: now + 120_000,
            availability: 'AVAILABLE',
          })
        })
      }
      const readout = screen.getByRole(role, { name: region })
      expect(await within(readout).findByText(shownPrice)).toBeInTheDocument()

      const ran = runs.since()
      expect(ran.length).toBeGreaterThan(0)
      for (const component of ['MarketPage', 'WorkspaceShell', 'Sidebar']) expect(ran).not.toContain(component)
      // The strip shows when the last message came, noted at most once a second (the first message and
      // the end of the second): twenty ticks, at most two runs.
      expect(ran.filter((component) => component === 'PulseStrip').length).toBeLessThanOrEqual(2)
    },
  )
})
