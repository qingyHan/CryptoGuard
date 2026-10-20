import 'vitest-canvas-mock'
import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'

import type { SampleName } from '@test/fixtures/samples'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { fakeRealtime } from '@test/realtime'
import { renderRoute } from '@test/render-route'

// The shell and the market page are lazy chunks; load them up front so the first test does not pay
// for transforming them inside its own time budget.
beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/app/shell/AccountMenu'), import('@/pages/market')])
}, 30_000)

afterEach(() => {
  vi.useRealTimers()
})

type Answer = SampleName | (() => Response | Promise<Response>)

interface Answers {
  list: Answer
  watchlist: Answer
  btc: Answer
  eth: Answer
  sources: Answer
}

const HEALTHY: Answers = {
  list: 'market/list.ok',
  watchlist: 'user/symbols.ok',
  btc: 'market/price.btc',
  eth: 'market/price.eth',
  sources: 'monitor/sources.healthy',
}

/** A response that the backend failed. */
const failing = (): Response => HttpResponse.json({ code: 500, message: '服务内部错误' }, { status: 500 })

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

/** The answer for a read: the given one, or for a list the one for this call, the last repeating. */
function pick(given: Answer | Answer[], call: number): Answer {
  const answers = Array.isArray(given) ? given : [given]
  return answers[Math.min(call, answers.length - 1)] ?? 'market/list.ok'
}

const answer = (chosen: Answer): Response | Promise<Response> =>
  typeof chosen === 'function' ? chosen() : respondWith(chosen)

/** Serves the market page, counting each read; `overrides` answer in place of the healthy samples. */
function serveMarket(overrides: Partial<Record<keyof Answers, Answer | Answer[]>> = {}) {
  const calls = { list: 0, watchlist: 0, btc: 0, eth: 0, sources: 0, kline: [] as string[] }
  const given = (key: keyof Answers): Answer | Answer[] => overrides[key] ?? HEALTHY[key]
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.get('/api/monitor/overview', () => respondWith('monitor/overview.ok')),
    http.get('/api/market/list', () => answer(pick(given('list'), calls.list++))),
    http.get('/api/user/symbols', () => answer(pick(given('watchlist'), calls.watchlist++))),
    http.get('/api/monitor/sources', () => answer(pick(given('sources'), calls.sources++))),
    http.get('/api/market/price', ({ request }) => {
      const symbol = new URL(request.url).searchParams.get('symbol')
      if (symbol === 'ETH-USDT') return answer(pick(given('eth'), calls.eth++))
      if (symbol === 'BTC-USDT') return answer(pick(given('btc'), calls.btc++))
      return respondWith('market/price.not-found')
    }),
    http.get('/api/market/kline', ({ request }) => {
      const url = new URL(request.url)
      calls.kline.push(`${url.searchParams.get('symbol') ?? ''} ${url.searchParams.get('interval') ?? ''}`)
      return respondWith('market/kline.btc')
    }),
  )
  return calls
}

async function renderMarket(path = '/market') {
  const realtime = fakeRealtime()
  const rendered = await renderRoute({ history: [path], platform: { realtime: realtime.open } })
  await screen.findByRole('heading', { name: '行情中心', level: 1 })
  return { ...rendered, realtime }
}

const watchlist = (): HTMLElement => screen.getByRole('navigation', { name: /^自选/ })
const quotePanel = (): HTMLElement => screen.getByRole('region', { name: /USDT$/ })
const sourcesPanel = (): HTMLElement => screen.getByRole('region', { name: '多源对比' })
const rowOf = (table: HTMLElement, name: string): HTMLElement => {
  const row = within(table)
    .getAllByRole('row')
    .find((each) => within(each).queryByText(name) !== null)
  if (row === undefined) throw new Error(`no row for ${name}`)
  return row
}

describe('market · the followed pairs', () => {
  it('lists the followed pairs in order with price, quote currency and the day’s change [B-M7-12] [B-M7-13]', async () => {
    serveMarket()
    await renderMarket()

    const list = watchlist()
    await within(list).findByText('67,412.50 USDT')
    const buttons = within(list).getAllByRole('button')
    expect(buttons.map((button) => button.textContent)).toEqual([
      expect.stringContaining('BTC'),
      expect.stringContaining('ETH'),
      expect.stringContaining('BNB'),
      expect.stringContaining('SOL'),
    ])
    expect(buttons[0]).toHaveTextContent('+0.82%')
    expect(buttons[1]).toHaveTextContent('−1.20%')
    expect(buttons[2]).toHaveTextContent('0.00%')
    expect(buttons[3]).toHaveTextContent('--')
    expect(list).toHaveTextContent('上涨 1 · 下跌 1')
    expect(buttons[0]).toHaveAttribute('aria-current', 'true')
  })

  it('makes the chosen pair the page’s pair, in the address too, and reads its candles [B-M7-17]', async () => {
    const calls = serveMarket()
    const { router } = await renderMarket()
    await within(quotePanel()).findByText('67,412.50')

    await userEvent.click(within(watchlist()).getByRole('button', { name: /ETH/ }))

    expect(router.state.location.search).toMatchObject({ symbol: 'ETH-USDT' })
    expect(await within(quotePanel()).findByText('3,486.72')).toBeInTheDocument()
    await waitFor(() => {
      expect(calls.kline).toContain('ETH-USDT 1h')
    })
    expect(within(watchlist()).getByRole('button', { name: /ETH/ })).toHaveAttribute('aria-current', 'true')
  })

  it('opens on the pair and interval in the address, written any way a person would', async () => {
    const calls = serveMarket()
    await renderMarket('/market?symbol=eth_usdt&interval=4h')

    expect(await within(quotePanel()).findByText('3,486.72')).toBeInTheDocument()
    expect(screen.getByRole('radio', { name: '4 小时' })).toBeChecked()
    await waitFor(() => {
      expect(calls.kline).toEqual(['ETH-USDT 4h'])
    })
  })

  it('falls back to 1 hour for an interval it does not know', async () => {
    serveMarket()
    await renderMarket('/market?interval=2w')
    expect(await screen.findByRole('radio', { name: '1 小时' })).toBeChecked()
  })

  it('lists every tracked pair when the watchlist cannot be read, and says so', async () => {
    serveMarket({ watchlist: failing })
    await renderMarket()

    expect(await screen.findByText('自选暂不可用')).toBeInTheDocument()
    expect(screen.getByText(/下面列出后端正在采集的全部交易对/)).toBeInTheDocument()
    expect(await within(watchlist()).findAllByRole('button')).toHaveLength(4)
  })
})

describe('market · the list’s states [B-M7-14]', () => {
  it('keeps the prices it had when a refresh fails, says so, and drops the notice when it recovers', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    serveMarket({ list: ['market/list.ok', failing, 'market/list.ok'] })
    await renderMarket()
    await within(watchlist()).findByText('67,412.50 USDT')

    await act(async () => {
      vi.advanceTimersByTime(5_000)
    })
    expect(await within(watchlist()).findByText(/行情列表刷新失败/)).toBeInTheDocument()
    expect(within(watchlist()).getByText('67,412.50 USDT')).toBeInTheDocument()

    await act(async () => {
      vi.advanceTimersByTime(5_000)
    })
    await waitFor(() => {
      expect(within(watchlist()).queryByText(/行情列表刷新失败/)).not.toBeInTheDocument()
    })
  })

  it('takes a list that is not a list as a failure, not as a market with nothing in it', async () => {
    serveMarket({ list: 'market/list.invalid' })
    await renderMarket()
    expect(await within(watchlist()).findAllByText('价格暂不可用')).toHaveLength(4)
  })
})

describe('market · the pair’s quote [B-M7-04] [B-M7-05]', () => {
  it('calls the price fused only for a fused snapshot, and gives the spread, confidence and quoted sources', async () => {
    serveMarket()
    await renderMarket()

    const panel = quotePanel()
    expect(await within(panel).findByText('融合价')).toBeInTheDocument()
    expect(within(panel).getByText('8.40（0.012%）')).toBeInTheDocument()
    expect(within(panel).getByText('93.0%')).toBeInTheDocument()
    expect(within(panel).getByText('2 / 3')).toBeInTheDocument()
    expect(within(panel).getByText('67,890.10')).toBeInTheDocument()
    expect(within(panel).getByText('5,036.72 BTC')).toBeInTheDocument()
  })

  it('does not call a historical fallback the fused price, and shows unknown figures as dashes', async () => {
    serveMarket({
      btc: () =>
        HttpResponse.json({
          code: 200,
          message: 'Success',
          data: {
            symbol: 'BTC-USDT',
            price: 67000,
            quoteOrigin: 'HISTORICAL_KLINE',
            timestamp: '2026-10-18T02:05:00Z',
          },
        }),
    })
    await renderMarket()

    const panel = quotePanel()
    expect(await within(panel).findByText('历史 K 线价')).toBeInTheDocument()
    expect(within(panel).queryByText('融合价')).not.toBeInTheDocument()
    const confidence = within(panel).getByText('融合置信度').nextElementSibling
    expect(confidence).toHaveTextContent('—')
    expect(within(panel).getByText('各源价差').nextElementSibling).toHaveTextContent('—')
    expect(panel).not.toHaveTextContent('0.0%')
  })
})

describe('market · the sources side by side [B-M7-01] [B-M7-02] [B-M7-03]', () => {
  it('shows each source’s connection, quote, weight with its share, and why one was left out', async () => {
    serveMarket()
    await renderMarket()

    const table = await within(sourcesPanel()).findByRole('table', { name: 'BTC 各来源对比' })
    expect(rowOf(table, 'Binance')).toHaveTextContent('在线 · 4 个交易对')
    expect(rowOf(table, 'Binance')).toHaveTextContent('67,418.20')
    expect(rowOf(table, 'Binance')).toHaveTextContent('采纳')
    expect(rowOf(table, 'Binance')).toHaveTextContent('权重 0.620 · 占 62.0%')
    expect(rowOf(table, 'OKX')).toHaveTextContent('降权')
    expect(rowOf(table, 'Bybit')).toHaveTextContent('无报价')
    expect(rowOf(table, 'Bybit')).toHaveTextContent('综合信任 0.15，不高于 0.2，未参与融合')
    expect(rowOf(table, 'Binance')).toHaveTextContent('快照时有效 · 1.000')
  })

  it('reads connections it cannot tell as unknown: offline, a connection that is not a yes or no', async () => {
    serveMarket({ sources: 'monitor/sources.mixed' })
    await renderMarket()

    const table = await within(sourcesPanel()).findByRole('table')
    await waitFor(() => {
      expect(rowOf(table, 'OKX')).toHaveTextContent('离线')
    })
    expect(rowOf(table, 'Bybit')).toHaveTextContent('状态未知')
    expect(rowOf(table, 'Binance')).toHaveTextContent('在线 · 4 个交易对')
  })

  it('reads every connection as unknown when the backend does not stand behind its evidence, or it fails', async () => {
    serveMarket({ sources: 'monitor/sources.unavailable' })
    await renderMarket()
    const table = await within(sourcesPanel()).findByRole('table')
    await waitFor(() => {
      expect(within(table).getAllByText('状态未知')).toHaveLength(3)
    })
  })

  it('says the connections failed, keeping the rest of the comparison', async () => {
    serveMarket({ sources: failing })
    await renderMarket()
    expect(await within(sourcesPanel()).findByText('交易所连通状态读取失败，暂按未知显示。')).toBeInTheDocument()
    expect(within(sourcesPanel()).getByRole('table')).toHaveTextContent('67,418.20')
  })

  it('keeps the last snapshot when its refresh fails, marked as such, and clears it at once for another pair', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    const gate = deferred()
    serveMarket({
      btc: ['market/price.btc', failing],
      eth: async () => {
        await gate.promise
        return respondWith('market/price.eth')
      },
    })
    await renderMarket()
    await within(sourcesPanel()).findByRole('table')

    await act(async () => {
      vi.advanceTimersByTime(5_000)
    })
    expect(await within(sourcesPanel()).findByText('权重与信任刷新失败，显示的是上次的快照。')).toBeInTheDocument()
    expect(within(sourcesPanel()).getByRole('table')).toHaveTextContent('67,418.20')

    await userEvent.click(within(watchlist()).getByRole('button', { name: /ETH/ }))
    expect(within(sourcesPanel()).queryByRole('table')).not.toBeInTheDocument()
    expect(within(quotePanel()).getByText('读取中…')).toBeInTheDocument()
    gate.release()
    expect(await within(quotePanel()).findByText('3,486.72')).toBeInTheDocument()
  })
})

describe('market · reading and refreshing', () => {
  it('asks for the list every 5 s without pushes, and for candles only every 30 s [B-M7-15]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    const calls = serveMarket()
    await renderMarket()
    await waitFor(() => {
      expect(calls.list).toBe(1)
      expect(calls.kline).toHaveLength(1)
    })

    await act(async () => {
      vi.advanceTimersByTime(5_000)
    })
    await waitFor(() => {
      expect(calls.list).toBe(2)
    })
    expect(calls.kline).toHaveLength(1)

    await act(async () => {
      vi.advanceTimersByTime(25_000)
    })
    await waitFor(() => {
      expect(calls.kline).toHaveLength(2)
    })
  })

  it('asks for the list every 15 s while pushes arrive, and shows a newer pushed price', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    const calls = serveMarket()
    const { realtime } = await renderMarket()
    await within(watchlist()).findByText('67,412.50 USDT')
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/price/ETH-USDT')
    })
    const before = calls.list

    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    expect(calls.list).toBe(before)

    act(() => {
      realtime.deliver('/topic/price/ETH-USDT', {
        stdSymbol: 'ETH-USDT',
        fusedPrice: 3500.5,
        timestamp: '2026-10-18T02:06:00Z',
      })
    })
    expect(await within(watchlist()).findByText('3,500.50 USDT')).toBeInTheDocument()
  })

  it('stops at unmount: answers that arrive later write nothing [B-M7-07]', async () => {
    const gate = deferred()
    const calls = serveMarket({
      list: async () => {
        await gate.promise
        return respondWith('market/list.ok')
      },
    })
    const { unmount } = await renderMarket()
    await waitFor(() => {
      expect(calls.list).toBe(1)
    })

    unmount()
    gate.release()
    await new Promise((resolve) => setTimeout(resolve, 50))

    expect(document.body.textContent).toBe('')
    expect(calls.list).toBe(1)
  })
})
