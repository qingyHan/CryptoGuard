import { act, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it } from 'vitest'

import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { fakeRealtime } from '@test/realtime'
import { renderRoute } from '@test/render-route'

// The shell and its overlays are lazy chunks; load them once up front so the first test does not pay
// for transforming them inside its own time budget.
beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/app/shell/AccountMenu'),
    import('@/app/shell/CommandPalette'),
    import('@/pages/settings'),
  ])
}, 30_000)

interface Served {
  priceRequests: string[]
}

function serveWorkspace({ unread = 'ok' }: { unread?: 'ok' | 'failed' } = {}): Served {
  const served: Served = { priceRequests: [] }
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/market/price', ({ request }) => {
      const url = new URL(request.url)
      served.priceRequests.push(url.search)
      return respondWith(url.searchParams.get('symbol') === 'ETH-USDT' ? 'market/price.eth' : 'market/price.btc')
    }),
    http.get('/api/alerts/unread/count', () =>
      unread === 'ok' ? respondWith('alerts/unread-count.ok') : HttpResponse.json({ code: 500 }, { status: 500 }),
    ),
  )
  return served
}

async function renderWorkspace(unread: 'ok' | 'failed' = 'ok') {
  const realtime = fakeRealtime()
  const served = serveWorkspace({ unread })
  const rendered = await renderRoute({ history: ['/settings'], platform: { realtime: realtime.open } })
  const strip = await screen.findByRole('region', { name: '脉搏条' })
  return { ...rendered, realtime, served, strip }
}

describe('pulse strip', () => {
  it('connects the realtime link with the session token and follows its state', async () => {
    const { realtime, strip } = await renderWorkspace()

    await waitFor(() => {
      expect(realtime.lastAuthorization()).toBe('Bearer refreshed-token-for-analyst')
    })
    expect(within(strip).getByRole('status')).toHaveTextContent('连接中')

    act(() => {
      realtime.connect()
    })
    expect(within(strip).getByRole('status')).toHaveTextContent('实时')

    act(() => {
      realtime.drop()
    })
    expect(within(strip).getByRole('status')).toHaveTextContent('重连中 · 轮询')
  })

  it('shows the fused price and how its sources stand, without inventing a tolerance', async () => {
    const { strip, served } = await renderWorkspace()

    expect(await within(strip).findByText('67,412.50')).toBeInTheDocument()
    expect(within(strip).getByText('2 源 · 剔除 1')).toBeInTheDocument()
    expect(within(strip).getByText('BTC 各源相对融合价的偏离：1 个采纳，1 个降权，1 个剔除')).toBeInTheDocument()
    expect(within(strip).queryByText('+8')).not.toBeInTheDocument()
    expect(served.priceRequests).toContain('?symbol=BTC-USDT&source=fused')
  })

  it('takes a newer price from the realtime push, and ignores an older one', async () => {
    const { strip, realtime } = await renderWorkspace()
    await within(strip).findByText('67,412.50')
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/price/BTC-USDT')
    })

    const push = {
      stdSymbol: 'BTC-USDT',
      fusedPrice: 67500,
      timestamp: '2026-10-18T02:06:00Z',
      sourcePrices: { binance: 67501, okx: 67499 },
      sourceTrust: { binance: 1, okx: 1 },
      sourceRollingTrust: { binance: {}, okx: {} },
      sourceEventTimes: {},
    }
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push)
    })
    // Pushed quotes reach the page on the next animation frame.
    expect(await within(strip).findByText('67,500.00')).toBeInTheDocument()
    expect(within(strip).getByText('2 源')).toBeInTheDocument()

    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', { ...push, fusedPrice: 60000, timestamp: '2026-10-18T02:00:00Z' })
      realtime.deliver('/topic/price/BTC-USDT', { stdSymbol: 'ETH-USDT', fusedPrice: 1 })
      realtime.deliver('/topic/price/BTC-USDT', 'not a price')
    })
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(within(strip).getByText('67,500.00')).toBeInTheDocument()
    expect(within(strip).getByText(/刚刚|秒前/)).toBeInTheDocument()
  })

  it('shows the unread alert count', async () => {
    const { strip } = await renderWorkspace()
    expect(await within(strip).findByText('12')).toBeInTheDocument()
  })

  it('says the count is unknown when it could not be read', async () => {
    const { strip } = await renderWorkspace('failed')
    expect(await within(strip).findByText('未知')).toBeInTheDocument()
  })
})
