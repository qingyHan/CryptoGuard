import 'vitest-canvas-mock'
import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'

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
    import('@/pages/dashboard'),
    import('@/app/shell/StatusCenter'),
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

/** A response the backend failed. */
const failing = (): Response => HttpResponse.json({ code: 500, message: '服务内部错误' }, { status: 500 })

/** Opens the status center from the strip and returns its panel. */
async function openStatusCenter(strip: HTMLElement): Promise<HTMLElement> {
  const button = await within(strip).findByRole('button', { name: /^系统状态/ })
  await userEvent.click(button)
  return screen.findByRole('region', { name: '系统状态' })
}

/** The status center's row for one service. */
const rowOf = (panel: HTMLElement, name: string): HTMLElement => {
  const row = within(panel)
    .getAllByRole('listitem')
    .find((item) => within(item).queryByText(name, { exact: true }) !== null)
  if (row === undefined) throw new Error(`no row for ${name}`)
  return row
}

describe('status center', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('sums up the monitored services on the strip, naming how many need a look', async () => {
    server.use(
      http.get('/api/monitor/overview', () => respondWith('monitor/overview.flink-short')),
      http.get('/api/monitor/sources', () => respondWith('monitor/sources.degraded')),
    )
    const { strip } = await renderWorkspace()

    const button = await within(strip).findByRole('button', { name: '系统状态：2 项异常' })
    expect(button).toHaveAttribute('aria-expanded', 'false')
  })

  it('says the services are fine when every one of them is', async () => {
    const { strip } = await renderWorkspace()
    expect(await within(strip).findByRole('button', { name: '系统状态：服务正常' })).toBeInTheDocument()
  })

  it('lists each service with its state, figure, reason and when it was last read', async () => {
    server.use(
      http.get('/api/monitor/overview', () => respondWith('monitor/overview.flink-short')),
      http.get('/api/monitor/sources', () => respondWith('monitor/sources.degraded')),
    )
    const { strip } = await renderWorkspace()
    await within(strip).findByRole('button', { name: '系统状态：2 项异常' })
    const panel = await openStatusCenter(strip)

    expect(
      within(panel)
        .getAllByRole('listitem')
        .map((item) => item.querySelector('h3')?.textContent),
    ).toEqual(['实时链路', '监测接口', '采集', 'Kafka', 'Flink', 'ClickHouse', '行情源覆盖'])
    expect(rowOf(panel, '实时链路')).toHaveTextContent('连接中')
    expect(rowOf(panel, '监测接口')).toHaveTextContent('正常')
    expect(rowOf(panel, '采集')).toHaveTextContent('3 / 3 个交易所在线')
    expect(rowOf(panel, 'Flink')).toHaveTextContent('降级')
    expect(rowOf(panel, 'Flink')).toHaveTextContent('作业 5 / 7')
    expect(rowOf(panel, 'Flink')).toHaveTextContent(/未运行：/)
    expect(rowOf(panel, '行情源覆盖')).toHaveTextContent('9 个交易对的来源不足')
    expect(rowOf(panel, 'Kafka')).toHaveTextContent(/读取于 (刚刚|\d+ 秒前)/)
    expect(within(panel).getByRole('link', { name: '打开运行总览' })).toHaveAttribute('href', '/dashboard')
  })

  it('keeps the last reading when a later read fails, and says why and since when', async () => {
    let fail = false
    server.use(http.get('/api/monitor/overview', () => (fail ? failing() : respondWith('monitor/overview.ok'))))
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    const { strip } = await renderWorkspace()
    await within(strip).findByRole('button', { name: '系统状态：服务正常' })

    fail = true
    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    const panel = await openStatusCenter(strip)
    await waitFor(() => {
      expect(rowOf(panel, '监测接口')).toHaveTextContent('服务内部错误')
    })
    expect(rowOf(panel, 'Kafka')).toHaveTextContent('运行中')
    expect(rowOf(panel, 'Kafka')).toHaveTextContent('读取失败，显示的是上次读数')
  })

  it('reads a service it may not read as unknown and shows nothing from it', async () => {
    server.use(
      http.get('/api/monitor/overview', () => respondWith('admin/forbidden')),
      http.get('/api/monitor/sources', () => respondWith('admin/forbidden')),
    )
    const { strip } = await renderWorkspace()
    await within(strip).findByRole('button', { name: '系统状态：6 项未知' })
    const panel = await openStatusCenter(strip)

    expect(rowOf(panel, '监测接口')).toHaveTextContent('无权访问')
    expect(rowOf(panel, 'Kafka')).toHaveTextContent('状态未知')
    expect(rowOf(panel, 'Kafka')).not.toHaveTextContent('条/秒')
  })

  it('closes on Escape, returning focus to its button, and when focus moves elsewhere', async () => {
    const { strip } = await renderWorkspace()
    const panel = await openStatusCenter(strip)
    const button = within(strip).getByRole('button', { name: /^系统状态/ })
    expect(button).toHaveAttribute('aria-expanded', 'true')

    await userEvent.keyboard('{Escape}')
    expect(panel).not.toBeVisible()
    expect(button).toHaveFocus()

    await userEvent.click(button)
    expect(panel).toBeVisible()
    await userEvent.tab({ shift: true })
    expect(panel).not.toBeVisible()
  })

  it('shares one reading with the dashboard: one request per refresh, not one per place', async () => {
    let overviews = 0
    server.use(
      http.get('/api/monitor/overview', () => {
        overviews += 1
        return respondWith('monitor/overview.ok')
      }),
    )
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    serveWorkspace()
    await renderRoute({ history: ['/dashboard'] })
    await screen.findByRole('heading', { name: '运行总览', level: 1 })
    await waitFor(() => {
      expect(overviews).toBe(1)
    })

    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    await waitFor(() => {
      expect(overviews).toBe(2)
    })
  })
})
