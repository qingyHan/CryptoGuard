import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { digitsFor } from '@/pages/market/figures'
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

/** Media queries as on a screen `width` pixels wide (the shared setup answers as a narrow one). */
function screenWidth(width: number): void {
  const original = window.matchMedia
  window.matchMedia = (query: string): MediaQueryList => {
    const list = original(query)
    const minimum = /min-width:\s*(\d+)px/.exec(query)?.[1]
    return minimum === undefined ? list : Object.assign(list, { matches: width >= Number(minimum) })
  }
}
const narrowScreens = window.matchMedia
// The page is laid out for a desktop: its tests run on one unless they say otherwise.
beforeEach(() => {
  screenWidth(1440)
})

afterEach(() => {
  vi.useRealTimers()
  window.matchMedia = narrowScreens
})

type Answer = SampleName | (() => Response | Promise<Response>)

interface Answers {
  list: Answer
  watchlist: Answer
  btc: Answer
  eth: Answer
  sources: Answer
  signals: Answer
  levels: Answer
  window: Answer
  funding: Answer
  save: Answer
  custom: Answer
}

const HEALTHY: Answers = {
  list: 'market/list.ok',
  watchlist: 'user/symbols.ok',
  btc: 'market/price.btc',
  eth: 'market/price.eth',
  sources: 'monitor/sources.healthy',
  signals: 'analysis/signals.1m',
  levels: 'analysis/levels.ok',
  window: 'market/kline.btc',
  funding: 'market/funding.observed',
  save: () => HttpResponse.json({ code: 200, message: 'Success', data: { selectedSymbols: [] } }),
  custom: () => HttpResponse.json({ code: 500 }, { status: 500 }),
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
  const calls = {
    list: 0,
    watchlist: 0,
    btc: 0,
    eth: 0,
    sources: 0,
    signals: [] as string[],
    levels: [] as string[],
    window: [] as string[],
    funding: [] as string[],
    saves: [] as unknown[],
    customs: [] as unknown[],
    kline: [] as string[],
  }
  const given = (key: keyof Answers): Answer | Answer[] => overrides[key] ?? HEALTHY[key]
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.get('/api/monitor/overview', () => respondWith('monitor/overview.ok')),
    http.get('/api/market/list', () => answer(pick(given('list'), calls.list++))),
    http.get('/api/user/symbols', () => {
      calls.watchlist += 1
      // After a save the backend holds the saved list.
      const saved = calls.saves.at(-1)
      if (overrides.watchlist === undefined && typeof saved === 'object' && saved !== null && 'symbols' in saved) {
        return HttpResponse.json({
          code: 200,
          message: 'Success',
          data: { selectedSymbols: saved.symbols, availableSymbols: [], maxSelectable: 20 },
        })
      }
      return answer(pick(given('watchlist'), calls.watchlist - 1))
    }),
    http.get('/api/monitor/sources', () => answer(pick(given('sources'), calls.sources++))),
    http.get('/api/market/price', ({ request }) => {
      const symbol = new URL(request.url).searchParams.get('symbol')
      if (symbol === 'ETH-USDT') return answer(pick(given('eth'), calls.eth++))
      if (symbol === 'BTC-USDT') return answer(pick(given('btc'), calls.btc++))
      return respondWith('market/price.not-found')
    }),
    http.get('/api/analysis/model/signals', ({ request }) => {
      const url = new URL(request.url)
      calls.signals.push(`${url.searchParams.get('symbol') ?? ''} ${url.searchParams.get('timeframe') ?? ''}`)
      return answer(pick(given('signals'), calls.signals.length - 1))
    }),
    http.get('/api/analysis/levels/:symbol', ({ request, params }) => {
      const hours = new URL(request.url).searchParams.get('hours') ?? ''
      calls.levels.push(`${String(params['symbol'])} ${hours}`)
      return answer(pick(given('levels'), calls.levels.length - 1))
    }),
    http.get('/api/user/preferences/symbols/quote-currencies', () => respondWith('user/quote-currencies.ok')),
    http.put('/api/user/symbols', async ({ request }) => {
      const body: unknown = await request.json()
      calls.saves.push(body)
      const chosen = pick(given('save'), calls.saves.length - 1)
      if (typeof chosen !== 'function' || overrides.save !== undefined) return answer(chosen)
      const symbols = typeof body === 'object' && body !== null && 'symbols' in body ? body.symbols : []
      return HttpResponse.json({ code: 200, message: 'Success', data: { selectedSymbols: symbols } })
    }),
    http.post('/api/user/preferences/symbols/custom', async ({ request }) => {
      calls.customs.push(await request.json())
      return answer(pick(given('custom'), calls.customs.length - 1))
    }),
    http.get('/api/market/funding-rates/:symbol', ({ request, params }) => {
      const url = new URL(request.url)
      calls.funding.push(
        [params['symbol'], url.searchParams.get('hours'), url.searchParams.get('limit')].map(String).join(' '),
      )
      return answer(pick(given('funding'), calls.funding.length - 1))
    }),
    http.get('/api/market/kline/:symbol', ({ request, params }) => {
      const url = new URL(request.url)
      calls.window.push(
        [
          params['symbol'],
          url.searchParams.get('interval'),
          url.searchParams.get('startTime'),
          url.searchParams.get('endTime'),
          url.searchParams.get('limit'),
        ]
          .map(String)
          .join(' '),
      )
      return answer(pick(given('window'), calls.window.length - 1))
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
  it('lists the followed pairs in order with price, quote currency and the day’s change, each a button that chooses the pair [B-M7-12→M43] [B-M7-13] [A-T7-21]', async () => {
    serveMarket()
    await renderMarket()

    const list = watchlist()
    await within(list).findByText('67,412.50 USDT')
    const buttons = within(list).getAllByRole('button', { name: /USDT/ })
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

  it('makes the chosen pair the page’s pair, in the address too, and reads its candles [B-M7-17] [A-W7-44→M43]', async () => {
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

  it('lists every tracked pair when the watchlist cannot be read, and says so [A-W7-44→M43]', async () => {
    serveMarket({ watchlist: failing })
    await renderMarket()

    expect(await screen.findByText('自选暂不可用')).toBeInTheDocument()
    expect(screen.getByText(/下面列出后端正在采集的全部交易对/)).toBeInTheDocument()
    expect(await within(watchlist()).findAllByRole('button', { name: /USDT/ })).toHaveLength(4)
  })
})

describe('market · the list’s states [B-M7-14→M43]', () => {
  it('keeps the prices it had when a refresh fails, says so, and drops the notice when it recovers [A-W7-18→M43]', async () => {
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
  it('withdraws a quote in the header and watchlist, keeps the candle history, then recovers on a newer calculation', async () => {
    serveMarket()
    const { realtime } = await renderMarket()
    await within(quotePanel()).findByText('67,412.50')
    const historySummary = (await within(chartPanel()).findByRole('figure')).textContent
    await waitFor(() => {
      expect(realtime.lastAuthorization()).toBe('Bearer refreshed-token-for-analyst')
    })
    act(() => {
      realtime.connect()
    })
    const generation = Date.now()
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        symbol: 'BTC-USDT',
        availability: 'UNAVAILABLE',
        generatedAt: generation,
      })
    })
    expect(await within(quotePanel()).findByText('当前暂无合格报价')).toBeInTheDocument()
    expect(within(quotePanel()).queryByText('67,412.50')).not.toBeInTheDocument()
    expect(within(watchlist()).getByRole('button', { name: /BTC/ })).toHaveTextContent('当前报价不可用')
    expect(screen.getByRole('heading', { name: 'K 线' })).toBeInTheDocument()
    expect(within(chartPanel()).getByRole('figure').textContent).toBe(historySummary)
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        symbol: 'BTC-USDT',
        fusedPrice: 68_100,
        timestamp: new Date(generation).toISOString(),
        availability: 'AVAILABLE',
        generatedAt: generation + 1,
        validUntil: generation + 60_000,
      })
    })
    expect(await within(quotePanel()).findByText('68,100.00')).toBeInTheDocument()
    expect(within(watchlist()).getByRole('button', { name: /BTC/ })).toHaveTextContent('68,100.00 USDT')
  })
  it('calls the price fused only for a fused snapshot, and gives the spread, confidence and quoted sources', async () => {
    serveMarket()
    await renderMarket()

    const panel = quotePanel()
    expect(await within(panel).findByText('融合价')).toBeInTheDocument()
    // The day's change comes from the market list; the snapshot's own change covers five minutes.
    expect(within(panel).getByText('+0.82%')).toBeInTheDocument()
    expect(within(panel).getByText('近 5 分钟').parentElement).toHaveTextContent('+0.05%')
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

  it('tells a late heartbeat from an exchange it cannot tell about, as the backend reports them', async () => {
    serveMarket({ sources: 'monitor/sources.mixed' })
    await renderMarket()

    const table = await within(sourcesPanel()).findByRole('table')
    await waitFor(() => {
      expect(rowOf(table, 'OKX')).toHaveTextContent('心跳超时')
    })
    expect(rowOf(table, 'Bybit')).toHaveTextContent('状态未知')
    expect(rowOf(table, 'Binance')).toHaveTextContent('在线 · 4 个交易对')
  })

  it('reads every connection as unknown when the backend does not stand behind its evidence', async () => {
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
    expect(await within(sourcesPanel()).findByText('交易所连通状态读取失败，按未知显示。')).toBeInTheDocument()
    expect(within(sourcesPanel()).getByRole('table')).toHaveTextContent('67,418.20')
  })

  it('shows no connection as current once a later read fails, and shows them again when it recovers', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    serveMarket({ sources: ['monitor/sources.healthy', failing, 'monitor/sources.healthy'] })
    await renderMarket()
    const table = await within(sourcesPanel()).findByRole('table')
    await waitFor(() => {
      expect(rowOf(table, 'Binance')).toHaveTextContent('在线 · 4 个交易对')
    })

    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    await waitFor(() => {
      expect(within(table).getAllByText('状态未知')).toHaveLength(3)
    })
    expect(within(sourcesPanel()).getByText('交易所连通状态读取失败，按未知显示。')).toBeInTheDocument()

    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    await waitFor(() => {
      expect(rowOf(table, 'Binance')).toHaveTextContent('在线 · 4 个交易对')
    })
    expect(within(sourcesPanel()).queryByText('交易所连通状态读取失败，按未知显示。')).not.toBeInTheDocument()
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

describe('market · on a phone', () => {
  it('lists each source as a card with the same facts as the table, nothing scrolling sideways', async () => {
    window.matchMedia = narrowScreens
    serveMarket()
    await renderMarket()
    const cards = await screen.findByRole('list', { name: 'BTC 各来源对比' })
    expect(screen.queryByRole('table', { name: 'BTC 各来源对比' })).not.toBeInTheDocument()
    const items = within(cards).getAllByRole('listitem')
    expect(items.length).toBeGreaterThan(0)
    const first = items[0] ?? document.body
    for (const fact of ['来源', '连通', '报价', '偏离', '融合', '滚动信任']) {
      expect(within(first).getByText(fact, { selector: 'dt' })).toBeInTheDocument()
    }
  })
})

describe('market · reading and refreshing', () => {
  it('asks for the list every 5 s without pushes, and for candles only every 30 s [B-M7-15→M43] [A-R7-24→M43] [A-R7-18→M69] [A-W7-38→M43]', async () => {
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

  it('asks for the list every 15 s while pushes arrive, and shows a newer pushed price [B-M7-15→M43] [A-R7-24→M43]', async () => {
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
    await act(async () => {
      vi.advanceTimersByTime(5_000)
    })
    await waitFor(() => {
      expect(calls.list).toBe(before + 1)
    })

    act(() => {
      realtime.deliver('/topic/price/ETH-USDT', {
        stdSymbol: 'ETH-USDT',
        fusedPrice: 3500.5,
        timestamp: '2026-10-18T02:06:00Z',
      })
    })
    expect(await within(watchlist()).findByText('3,500.50 USDT')).toBeInTheDocument()
  })

  it('stops at unmount: a read still in flight is cancelled, its late answer reaches nothing, and nothing is asked again [B-M7-07→M43]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    const gate = deferred()
    const calls = serveMarket({
      list: async () => {
        await gate.promise
        return respondWith('market/list.ok')
      },
    })
    const { unmount, queryClient } = await renderMarket()
    await waitFor(() => {
      expect(calls.list).toBe(1)
    })
    const kline = calls.kline.length

    unmount()
    gate.release()
    await act(async () => {
      vi.advanceTimersByTime(60_000)
    })

    expect(queryClient.getQueryCache().find({ queryKey: ['market', 'tickers'] })?.state.data).toBeUndefined()
    expect(calls.list).toBe(1)
    expect(calls.kline).toHaveLength(kline)
  })
})

const chartPanel = (): HTMLElement => screen.getByRole('region', { name: 'K 线' })
const momentStatus = (): HTMLElement => within(chartPanel()).getByRole('status')

describe('market · signals and levels on the chart [B-M7-09]', () => {
  it('marks each buy and sell on the candle that holds it, leaving out those outside the chart', async () => {
    const calls = serveMarket()
    await renderMarket('/market?interval=1m')

    const panel = chartPanel()
    expect(await within(panel).findByRole('switch', { name: '信号 (2)' })).toBeChecked()
    expect(within(panel).getByText('最近信号：卖出')).toBeInTheDocument()
    expect(await within(panel).findByRole('figure', { name: 'BTC 1 分钟 K 线' })).toHaveTextContent('标出 2 个模型信号')
    expect(calls.signals).toEqual(['BTC-USDT 1m'])
    expect(within(panel).queryByText(/信号时间框架为/)).not.toBeInTheDocument()
  })

  it.each([
    ['4h', '4 小时'],
    ['1d', '1 天'],
  ])('does not ask for signals at %s and explains why [FR-24→M94]', async (interval, intervalLabel) => {
    const calls = serveMarket()
    await renderMarket('/market?interval=' + interval)
    expect(
      await within(chartPanel()).findByText(
        '后端只提供 1 分钟至 1 小时周期的模型信号，' + intervalLabel + ' 周期不标注信号。',
      ),
    ).toBeInTheDocument()
    expect(within(chartPanel()).getByRole('switch', { name: '信号 (0)' })).toBeInTheDocument()
    expect(calls.signals).toEqual([])
  })

  it('asks for the signals of each timeframe the backend serves at that timeframe [FR-24→M94]', async () => {
    const calls = serveMarket()
    await renderMarket('/market?interval=1h')
    await within(chartPanel()).findByRole('switch', { name: /信号/ })
    await waitFor(() => {
      expect(calls.signals).toEqual(['BTC-USDT 1h'])
    })
    expect(within(chartPanel()).queryByText(/不标注信号/)).not.toBeInTheDocument()
  })

  it('hides the signals when turned off, keeps what was read, and remembers the choice for the session', async () => {
    const calls = serveMarket()
    const { unmount } = await renderMarket('/market?interval=1m')
    const toggle = await within(chartPanel()).findByRole('switch', { name: '信号 (2)' })
    await within(chartPanel()).findByText('最近信号：卖出')

    await userEvent.click(toggle)
    expect(toggle).not.toBeChecked()
    expect(within(chartPanel()).queryByText('最近信号：卖出')).not.toBeInTheDocument()
    expect(within(chartPanel()).getByRole('figure')).not.toHaveTextContent('模型信号')
    expect(calls.signals).toHaveLength(1)

    unmount()
    await renderMarket('/market?interval=1m')
    expect(await within(chartPanel()).findByRole('switch', { name: /^信号/ })).not.toBeChecked()
    await userEvent.click(within(chartPanel()).getByRole('switch', { name: /^信号/ }))
    expect(await within(chartPanel()).findByText('最近信号：卖出')).toBeInTheDocument()
  })

  it('asks for the pivot levels over hours that match the interval, and says what they are', async () => {
    const calls = serveMarket()
    await renderMarket('/market?interval=1m')
    expect(
      await within(chartPanel()).findByText(/经典 Pivot（PP、R1\/R2、S1\/S2），基于最近 2 小时/),
    ).toBeInTheDocument()
    expect(within(chartPanel()).getByRole('switch', { name: '支撑/压力' })).toBeEnabled()

    await userEvent.click(screen.getByRole('radio', { name: '1 小时' }))
    await waitFor(() => {
      expect(calls.levels).toEqual(['BTC-USDT 2', 'BTC-USDT 120'])
    })
  })

  it('cannot turn on levels it has none of, and keeps the chart when signals and levels fail', async () => {
    serveMarket({
      levels: () => HttpResponse.json({ code: 200, message: 'Success', data: { symbol: 'BTC-USDT', pivotPoint: 0 } }),
      signals: failing,
    })
    await renderMarket('/market?interval=1m')
    await waitFor(() => {
      expect(within(chartPanel()).getByRole('switch', { name: '支撑/压力' })).toBeDisabled()
    })
    expect(await within(chartPanel()).findByText('模型信号读取失败，稍后会自动重试。')).toBeInTheDocument()
    expect(within(chartPanel()).getByRole('switch', { name: '信号 (0)' })).toBeInTheDocument()
    expect(await within(chartPanel()).findByRole('figure', { name: 'BTC 1 分钟 K 线' })).toBeInTheDocument()
  })
})

describe('market · the chart’s figures [B-M7-10→M80]', () => {
  it('writes prices by their size, and keeps the signals switch usable when there are none', async () => {
    serveMarket({
      signals: () =>
        HttpResponse.json({
          code: 200,
          message: 'Success',
          data: { symbol: 'BTC-USDT', timeframe: '1m', effectiveModel: 'rule-baseline', items: [] },
        }),
    })
    await renderMarket('/market?interval=1m')
    const chart = await within(chartPanel()).findByRole('figure', { name: 'BTC 1 分钟 K 线' })
    // Two decimals from 1 up: the latest close of the captured candles.
    expect(chart).toHaveTextContent(/最新收盘 \d{1,3}(,\d{3})*\.\d{2}(?!\d)/)
    const toggle = await within(chartPanel()).findByRole('switch', { name: '信号 (0)' })
    expect(within(chartPanel()).queryByText(/模型信号读取失败/)).not.toBeInTheDocument()
    expect(toggle).toBeEnabled()
    const wasOn = toggle.matches(':checked')
    await userEvent.click(toggle)
    expect(toggle.matches(':checked')).toBe(!wasOn)
  })

  it('takes more decimals the smaller the price', () => {
    expect([40_150, 1, 0.123_457, 0.01, 0.000_512].map(digitsFor)).toEqual([2, 2, 4, 4, 6])
  })
})

describe('market · a moment in the past [B-M7-08]', () => {
  const inSample = Date.parse('2026-10-18T02:03:20Z')

  it('reads the window around the moment, finds the candle that holds it, and leaves the overlays off', async () => {
    const calls = serveMarket()
    await renderMarket(`/market?symbol=BTC-USDT&interval=1m&at=${String(inSample)}`)

    await waitFor(() => {
      expect(momentStatus()).toHaveTextContent(/^历史窗口 · 已定位/)
    })
    expect(calls.window).toEqual(['BTC-USDT 1m 2026-10-18T01:13:00.000Z 2026-10-18T02:53:00.000Z 101'])
    expect(calls.kline).toEqual([])
    expect(calls.signals).toEqual([])
    expect(calls.levels).toEqual([])
    expect(within(chartPanel()).getByRole('switch', { name: /^信号/ })).toBeDisabled()
    expect(within(chartPanel()).getByRole('switch', { name: '支撑/压力' })).toBeDisabled()
  })

  it('asks for the UTC window of fifty candles either side, and says when no candle holds the moment', async () => {
    const calls = serveMarket()
    const at = Date.parse('2026-09-18T10:20:00Z')
    await renderMarket(`/market?symbol=ETH-USDT&interval=1h&at=${String(at)}`)

    await waitFor(() => {
      expect(momentStatus()).toHaveTextContent(/无对应 K 线$/)
    })
    expect(calls.window).toEqual(['ETH-USDT 1h 2026-09-16T08:00:00.000Z 2026-09-20T12:00:00.000Z 101'])
  })

  it('says an empty window is empty, and a failed one failed, with a retry', async () => {
    const calls = serveMarket({ window: ['market/kline.empty', failing, 'market/kline.btc'] })
    const { unmount } = await renderMarket(`/market?interval=1m&at=${String(inSample)}`)
    await waitFor(() => {
      expect(momentStatus()).toHaveTextContent(/^历史窗口暂无数据/)
    })
    unmount()

    await renderMarket(`/market?interval=1m&at=${String(inSample + 60_000)}`)
    await waitFor(() => {
      expect(momentStatus()).toHaveTextContent('历史窗口加载失败，请重试或返回最新行情')
    })
    await userEvent.click(within(chartPanel()).getByRole('button', { name: '重试' }))
    await waitFor(() => {
      expect(momentStatus()).toHaveTextContent(/^历史窗口 · 已定位/)
    })
    expect(calls.window).toHaveLength(3)
  })

  it('goes back to the live chart, dropping the moment and what pointed to it but keeping the pair', async () => {
    const calls = serveMarket()
    const { router } = await renderMarket(
      `/market?symbol=ETH-USDT&interval=1m&at=${String(inSample)}&alertId=A-1&evidenceNodeId=N-1&evidenceNodeType=price`,
    )
    await waitFor(() => {
      expect(momentStatus()).toBeInTheDocument()
    })

    await userEvent.click(within(chartPanel()).getByRole('button', { name: '返回最新行情' }))

    expect(router.state.location.search).toEqual({ symbol: 'ETH-USDT', interval: '1m' })
    await waitFor(() => {
      expect(calls.kline).toEqual(['ETH-USDT 1m'])
    })
    expect(within(chartPanel()).queryByRole('status')).not.toBeInTheDocument()
  })

  it.each(['abc', '-1', '1.5', '0'])('opens the live chart for a moment it cannot read (%s)', async (at) => {
    const calls = serveMarket()
    await renderMarket(`/market?interval=1m&at=${at}`)
    await waitFor(() => {
      expect(calls.kline).toEqual(['BTC-USDT 1m'])
    })
    expect(calls.window).toEqual([])
  })
})

const fundingPanel = (): HTMLElement => screen.getByRole('region', { name: '资金费率与期现基差' })

/** The value under a figure's label. */
function figureOf(panel: HTMLElement, label: string): Element | null {
  return within(panel).getByText(label).nextElementSibling
}

describe('market · funding and basis [B-M7-11]', () => {
  it('shows the latest funding, its simple annualization and the basis, and says what they are not', async () => {
    const calls = serveMarket()
    await renderMarket()

    const panel = fundingPanel()
    expect(await within(panel).findByText('已观测小时事实')).toBeInTheDocument()
    expect(figureOf(panel, '当前费率')).toHaveTextContent('+0.0100%')
    expect(within(panel).getByText('每 8 小时')).toBeInTheDocument()
    expect(figureOf(panel, '年化折算')).toHaveTextContent('+10.95%')
    expect(within(panel).getByText('简单年化，不代表收益')).toBeInTheDocument()
    expect(figureOf(panel, '期现基差')).toHaveTextContent('+0.012%')
    expect(within(panel).getByText('binance · premiumIndex')).toBeInTheDocument()
    expect(
      within(panel).getByText(/共 4 个样本；资金费率、基差和年化仅用于风险研判，不构成收益承诺/),
    ).toBeInTheDocument()
    expect(await within(panel).findByRole('figure', { name: 'BTC 资金费率与基差率走势' })).toBeInTheDocument()
    expect(calls.funding).toEqual(['BTC-USDT 720 720'])
  })

  it('keeps a real zero as zero and shows what it does not know as a dash', async () => {
    serveMarket({
      funding: () =>
        HttpResponse.json({
          code: 200,
          message: 'Success',
          data: {
            symbol: 'BTC-USDT',
            latest: { bucketTime: '2026-10-18T02:00:00', fundingRate: 0, fundingIntervalHours: 8 },
            history: [{ bucketTime: '2026-10-18T02:00:00', fundingRate: 0 }],
            count: 1,
            provenance: 'OBSERVED',
          },
        }),
    })
    await renderMarket()

    const panel = fundingPanel()
    await within(panel).findByText('已观测小时事实')
    expect(figureOf(panel, '当前费率')).toHaveTextContent('0.0000%')
    expect(figureOf(panel, '年化折算')).toHaveTextContent('—')
    expect(figureOf(panel, '期现基差')).toHaveTextContent('—')
    expect(figureOf(panel, '下次结算')).toHaveTextContent('—')
    expect(within(panel).getByText('标记价 / 指数价 — / —')).toBeInTheDocument()
    expect(within(panel).queryByRole('figure')).not.toBeInTheDocument()
  })

  it('says when the pair has no observed samples, without a chart', async () => {
    serveMarket({ funding: 'market/funding.none' })
    await renderMarket()
    const panel = fundingPanel()
    expect(await within(panel).findByText(/暂无已观测资金费率样本/)).toBeInTheDocument()
    expect(within(panel).getByText('暂无样本')).toBeInTheDocument()
    expect(within(panel).queryByRole('figure')).not.toBeInTheDocument()
  })

  it('takes an answer that contradicts itself as a failure, and reads again on retry', async () => {
    serveMarket({ funding: ['market/funding.inconsistent', 'market/funding.observed'] })
    await renderMarket()
    const panel = fundingPanel()
    expect(await within(panel).findByText('资金费率数据加载失败，可以稍后重试。')).toBeInTheDocument()

    await userEvent.click(within(panel).getByRole('button', { name: '重试' }))
    expect(await within(panel).findByText('已观测小时事实')).toBeInTheDocument()
  })

  it('reads the funding of the chosen pair', async () => {
    const calls = serveMarket()
    await renderMarket()
    await within(fundingPanel()).findByText('已观测小时事实')
    await userEvent.click(within(watchlist()).getByRole('button', { name: /ETH/ }))
    await waitFor(() => {
      expect(calls.funding).toEqual(['BTC-USDT 720 720', 'ETH-USDT 720 720'])
    })
  })
})

/** A successful custom add of `symbol`, as the backend answers it. */
const customAdded = (symbol: string) => (): Response =>
  HttpResponse.json({
    code: 200,
    message: 'Success',
    data: {
      addedSymbol: symbol,
      selectedSymbols: ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT', symbol],
      maxSelectable: 20,
      alreadySelected: false,
    },
  })

async function openEditor(): Promise<HTMLElement> {
  await userEvent.click(await within(watchlist()).findByRole('button', { name: '管理自选' }))
  return screen.findByRole('dialog', { name: '管理自选' })
}

const listed = (dialog: HTMLElement): string[] =>
  within(within(dialog).getByRole('region', { name: /^已选/ }))
    .getAllByRole('listitem')
    .map((item) => item.querySelector('span')?.textContent ?? '')

describe('market · editing the watchlist [B-M7-16]', () => {
  it('saves the chosen pairs in their order, then follows them; the page moves off a pair no longer followed [A-T7-19] [A-T7-21]', async () => {
    const calls = serveMarket()
    const { router } = await renderMarket()
    const dialog = await openEditor()
    expect(listed(dialog)).toEqual(['BTC/USDT', 'ETH/USDT', 'BNB/USDT', 'SOL/USDT'])

    await userEvent.click(within(dialog).getByRole('button', { name: '移除 BTC/USDT' }))
    await userEvent.click(within(dialog).getByRole('button', { name: '移除 BNB/USDT' }))
    await userEvent.click(within(dialog).getByRole('button', { name: '上移 SOL/USDT' }))
    expect(listed(dialog)).toEqual(['SOL/USDT', 'ETH/USDT'])
    await userEvent.click(within(dialog).getByRole('button', { name: '保存' }))

    expect(calls.saves).toEqual([{ symbols: ['SOL-USDT', 'ETH-USDT'] }])
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '管理自选' })).not.toBeInTheDocument()
    })
    expect(
      within(watchlist())
        .getAllByRole('button', { name: /USDT/ })
        .map((button) => button.textContent),
    ).toEqual([expect.stringContaining('SOL'), expect.stringContaining('ETH')])
    expect(router.state.location.search).toMatchObject({ symbol: 'SOL-USDT' })
  })

  it('keeps the dialog, the pair and the list when the save is refused, and says why', async () => {
    const calls = serveMarket({ save: 'admin/forbidden' })
    const { router } = await renderMarket('/market?symbol=BTC-USDT')
    const dialog = await openEditor()
    await userEvent.click(within(dialog).getByRole('button', { name: '移除 BTC/USDT' }))
    await userEvent.click(within(dialog).getByRole('button', { name: '保存' }))

    expect(await within(dialog).findByText('没有保存：无权访问')).toBeInTheDocument()
    expect(within(dialog).getByRole('button', { name: '保存' })).toBeEnabled()
    expect(calls.saves).toHaveLength(1)
    expect(router.state.location.search).toMatchObject({ symbol: 'BTC-USDT' })
    // The page behind the open dialog is hidden from assistive technology, so it is looked up as hidden.
    const behind = screen.getByRole('navigation', { name: /^自选/, hidden: true })
    expect(within(behind).getAllByRole('button', { name: /USDT/, hidden: true })).toHaveLength(4)
  })

  it('shows the backend’s reason when it refuses a pair', async () => {
    serveMarket({ save: 'user/symbols.invalid-pair' })
    await renderMarket()
    const dialog = await openEditor()
    await userEvent.click(within(dialog).getByRole('button', { name: '保存' }))
    expect(await within(dialog).findByText('没有保存：包含无效交易对: XYZ-USDT')).toBeInTheDocument()
  })

  it('checks a pair typed by code in the chosen quote currency, and undoes it on cancel [A-T7-19] [A-T7-22→M47]', async () => {
    const calls = serveMarket({ custom: customAdded('PEPE-USDC') })
    await renderMarket()
    const dialog = await openEditor()

    await userEvent.click(within(dialog).getByRole('radio', { name: 'USDC' }))
    await userEvent.type(within(dialog).getByRole('textbox', { name: '交易对代码' }), 'pepeusdc')
    await userEvent.click(within(dialog).getByRole('button', { name: '校验并加入' }))

    expect(await within(dialog).findByText('已校验并加入 PEPE/USDC，保存后生效。')).toBeInTheDocument()
    expect(calls.customs).toEqual([{ symbol: 'pepeusdc', quoteCurrency: 'USDC' }])
    expect(listed(dialog)).toContain('PEPE/USDC')

    await userEvent.click(within(dialog).getByRole('button', { name: '取消' }))
    expect(calls.saves).toEqual([{ symbols: ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'] }])
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '管理自选' })).not.toBeInTheDocument()
    })
  })

  it('undoes a pair added by code when the dialog is closed with Escape', async () => {
    const calls = serveMarket({ custom: customAdded('PEPE-USDT') })
    await renderMarket()
    const dialog = await openEditor()
    await userEvent.type(within(dialog).getByRole('textbox', { name: '交易对代码' }), 'PEPEUSDT')
    await userEvent.click(within(dialog).getByRole('button', { name: '校验并加入' }))
    await within(dialog).findByText('已校验并加入 PEPE/USDT，保存后生效。')

    await userEvent.keyboard('{Escape}')
    await waitFor(() => {
      expect(calls.saves).toEqual([{ symbols: ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'] }])
    })
  })

  it('undoes a pair added by code when the page is left with the dialog open', async () => {
    const calls = serveMarket({ custom: customAdded('PEPE-USDT') })
    const { router } = await renderMarket()
    const dialog = await openEditor()
    await userEvent.type(within(dialog).getByRole('textbox', { name: '交易对代码' }), 'PEPEUSDT')
    await userEvent.click(within(dialog).getByRole('button', { name: '校验并加入' }))
    await within(dialog).findByText('已校验并加入 PEPE/USDT，保存后生效。')

    await act(async () => {
      await router.navigate({ to: '/dashboard' })
    })
    await waitFor(() => {
      expect(calls.saves).toEqual([{ symbols: ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'] }])
    })
  })

  it('closes without writing anything when nothing was added by code', async () => {
    const calls = serveMarket()
    await renderMarket()
    const dialog = await openEditor()
    await userEvent.click(within(dialog).getByRole('button', { name: '移除 ETH/USDT' }))
    await userEvent.keyboard('{Escape}')

    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '管理自选' })).not.toBeInTheDocument()
    })
    expect(calls.saves).toEqual([])
    expect(within(watchlist()).getAllByRole('button', { name: /USDT/ })).toHaveLength(4)
  })

  it('stays open when the undo fails, saying what could not be undone', async () => {
    serveMarket({ custom: customAdded('PEPE-USDT'), save: failing })
    await renderMarket()
    const dialog = await openEditor()
    await userEvent.type(within(dialog).getByRole('textbox', { name: '交易对代码' }), 'PEPEUSDT')
    await userEvent.click(within(dialog).getByRole('button', { name: '校验并加入' }))
    await within(dialog).findByText('已校验并加入 PEPE/USDT，保存后生效。')

    await userEvent.click(within(dialog).getByRole('button', { name: '取消' }))
    expect(await within(dialog).findByText(/没能撤销刚加入的 PEPE\/USDT：服务内部错误/)).toBeInTheDocument()
    expect(screen.getByRole('dialog', { name: '管理自选' })).toBeInTheDocument()
  })

  it('says why a typed pair was refused, and asks for one when nothing was typed', async () => {
    serveMarket({ custom: 'user/symbols.invalid-pair' })
    await renderMarket()
    const dialog = await openEditor()
    await userEvent.click(within(dialog).getByRole('button', { name: '校验并加入' }))
    expect(within(dialog).getByText('请输入交易对代码，例如 BTCUSDT。')).toBeInTheDocument()

    await userEvent.type(within(dialog).getByRole('textbox', { name: '交易对代码' }), 'XYZUSDT')
    await userEvent.click(within(dialog).getByRole('button', { name: '校验并加入' }))
    expect(await within(dialog).findByText('没有加入：包含无效交易对: XYZ-USDT')).toBeInTheDocument()
  })

  it('stops adding at the limit the backend sets', async () => {
    serveMarket({
      watchlist: () =>
        HttpResponse.json({
          code: 200,
          message: 'Success',
          data: {
            selectedSymbols: ['BTC-USDT', 'ETH-USDT'],
            availableSymbols: [{ symbol: 'SOL-USDT' }],
            maxSelectable: 2,
          },
        }),
    })
    await renderMarket()
    const dialog = await openEditor()
    expect(within(dialog).getByRole('button', { name: '加入 SOL/USDT' })).toBeDisabled()
    expect(within(dialog).getByRole('textbox', { name: '交易对代码' })).toBeDisabled()
    expect(within(dialog).getByText('已达上限，先移除一个再添加。')).toBeInTheDocument()

    await userEvent.click(within(dialog).getByRole('button', { name: '移除 ETH/USDT' }))
    await userEvent.click(within(dialog).getByRole('button', { name: '加入 SOL/USDT' }))
    expect(listed(dialog)).toEqual(['BTC/USDT', 'SOL/USDT'])
  })
})

describe('market · answers that arrive late [B-M7-01] [B-M7-17]', () => {
  it('never lets the previous pair’s late answer overwrite the pair now chosen', async () => {
    const gate = deferred()
    serveMarket({
      btc: async () => {
        await gate.promise
        return respondWith('market/price.btc')
      },
    })
    await renderMarket()
    expect(await within(quotePanel()).findByText('读取中…')).toBeInTheDocument()

    await userEvent.click(within(watchlist()).getByRole('button', { name: /ETH/ }))
    expect(await within(quotePanel()).findByText('3,486.72')).toBeInTheDocument()
    gate.release()
    await new Promise((resolve) => setTimeout(resolve, 50))

    expect(within(quotePanel()).getByText('3,486.72')).toBeInTheDocument()
    expect(within(quotePanel()).queryByText('67,412.50')).not.toBeInTheDocument()
    expect(within(sourcesPanel()).getByRole('table', { name: 'ETH 各来源对比' })).toBeInTheDocument()
  })
})

describe('market · following fewer pairs [B-M7-16]', () => {
  it('stops listening to a pair once it is no longer followed', async () => {
    serveMarket()
    const { realtime } = await renderMarket()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/price/SOL-USDT')
    })

    await userEvent.click(await within(watchlist()).findByRole('button', { name: '管理自选' }))
    const dialog = await screen.findByRole('dialog', { name: '管理自选' })
    await userEvent.click(within(dialog).getByRole('button', { name: '移除 SOL/USDT' }))
    await userEvent.click(within(dialog).getByRole('button', { name: '保存' }))

    await waitFor(() => {
      expect(realtime.subscribed()).not.toContain('/topic/price/SOL-USDT')
    })
    expect(realtime.subscribed()).toContain('/topic/price/BTC-USDT')
  })
})
