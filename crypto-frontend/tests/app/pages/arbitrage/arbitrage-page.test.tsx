import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { sample } from '@test/fixtures/samples'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { fakeRealtime } from '@test/realtime'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/arbitrage')])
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
beforeEach(() => {
  screenWidth(1440)
})
afterEach(() => {
  window.matchMedia = narrowScreens
  vi.useRealTimers()
})

type Json = Record<string, unknown>
const isJson = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value)

/** The `data` of the sample with opportunities, with `change` applied. */
function okData(change: (data: Json) => Json = (data) => data): Json {
  const { body } = sample('arbitrage/opportunities.ok')
  const data = isJson(body) ? body['data'] : undefined
  if (!isJson(data)) throw new TypeError('The sample has no data.')
  return change(data)
}

const ok = (data: Json): Response => HttpResponse.json({ code: 200, message: 'Success', data })
const refused = (status: 401 | 403): Response =>
  HttpResponse.json({ code: status, message: 'Access Denied', success: false }, { status })
const broken = (): Response =>
  HttpResponse.json({ code: 500, message: '服务器内部错误', success: false }, { status: 500 })

type Answer = () => Response | Promise<Response>

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

/** Answers the reads of the opportunities in turn (the last repeating) and records each one's parameters. */
function serveArbitrage(answers: Answer[] = [() => ok(okData())]) {
  const reads: URLSearchParams[] = []
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/arbitrage/opportunities', ({ request }) => {
      reads.push(new URL(request.url).searchParams)
      const answer = answers[Math.min(reads.length - 1, answers.length - 1)] ?? answers[0]
      if (answer === undefined) throw new TypeError('No answer.')
      return answer()
    }),
  )
  return reads
}

async function renderArbitrage(path = '/arbitrage') {
  const realtime = fakeRealtime()
  const rendered = await renderRoute({ history: [path], platform: { realtime: realtime.open } })
  await screen.findByRole('heading', { name: '套利监控', level: 1 })
  return { ...rendered, realtime }
}

const table = (): Promise<HTMLElement> => screen.findByRole('table', { name: '套利机会' })
const conclusions = (): HTMLElement => screen.getByRole('region', { name: '净价差结论' })

/** A pushed opportunity as the backend sends it (`ArbitrageAlertEvent`). */
const pushed = (fields: Json = {}): Json => ({
  tenantId: 1,
  symbol: 'XRP-USDT',
  detectedAt: Date.parse('2026-10-23T10:05:00Z'),
  highExchange: 'binance',
  highPrice: 0.5521,
  lowExchange: 'okx',
  lowPrice: 0.5487,
  spread: 0.0034,
  spreadPct: 0.0062,
  durationMs: 900,
  exchangeCount: 3,
  sourceType: 'independent_job',
  sourceLabel: '独立套利作业',
  ...fields,
})

describe('arbitrage page · reading', () => {
  it('opens on 24 hours with net-spread conclusions, the backend summary per basis, and the cost waterfall [E-A7-30→M64] [E-A7-32] [FR-23→M93]', async () => {
    const reads = serveArbitrage()
    await renderArbitrage()
    const rows = within(await table()).getAllByRole('row')
    expect(rows).toHaveLength(5)
    expect(Object.fromEntries(reads[0] ?? [])).toEqual({ recentHours: '24', limit: '120' })

    const stats = conclusions()
    expect(within(stats).getByText('窗口内机会').nextElementSibling).toHaveTextContent('4')
    // Net spreads 0.42, 0.35 (0.60 − 0.25), 0.05 (0.30 − 0.25), −0.05 (0.20 − 0.25).
    expect(within(stats).getByText('平均净价差').nextElementSibling).toHaveTextContent('0.19%')
    expect(within(stats).getByText('最大净价差').nextElementSibling).toHaveTextContent('0.42%')
    expect(within(stats).getByText('套利频率').nextElementSibling).toHaveTextContent('4.0 次/天')
    expect(stats).toHaveTextContent(
      '后端汇总：净价差平均 0.42% · 最大 0.42%；毛价差（独立作业，未扣成本）平均 0.37% · 最大 0.60%',
    )
    expect(screen.queryByText('平均价差')).not.toBeInTheDocument()

    const [, mainline, independent] = rows
    expect(mainline).toHaveTextContent('OKX → Binance')
    expect(
      within(mainline ?? document.body).getByText('毛价差 0.67% 减往返成本 0.25%，净价差 0.42%'),
    ).toBeInTheDocument()
    expect(
      within(independent ?? document.body).getByText('毛价差 0.60% 减估算往返成本 0.25%，净价差 0.35%'),
    ).toBeInTheDocument()
    expect(within(independent ?? document.body).getByText('估算')).toBeInTheDocument()
    expect(within(mainline ?? document.body).queryByText('估算')).not.toBeInTheDocument()
    expect(screen.getByRole('list', { name: '活跃路线' })).toHaveTextContent(
      'OKX → Binance1 次 · 净价差 均值 0.42% · 峰值 0.42%',
    )
    expect(screen.getByRole('list', { name: '活跃路线' })).toHaveTextContent(
      'Bybit → OKX1 次 · 毛价差 均值 0.60% · 峰值 0.60%',
    )
    expect(screen.getByRole('list', { name: '活跃交易对' })).toHaveTextContent('BTC-USDT1 次 · 净价差峰值 0.42%')
    expect(screen.getByRole('region', { name: '来源健康' })).toHaveTextContent(
      '独立套利作业：已开启 · 窗口内 3 条 · 最近有数据',
    )
    // No separate realtime status card: the link's state is one line of the page.
    expect(screen.queryByRole('region', { name: /实时状态/ })).not.toBeInTheDocument()
  })

  it('reads the frequency over the window in the address [E-A7-04→M64]', async () => {
    serveArbitrage([
      () =>
        ok(
          okData((data) => {
            const summary = data['summary']
            return { ...data, summary: { ...(isJson(summary) ? summary : {}), total_alerts: 48 } }
          }),
        ),
    ])
    await renderArbitrage('/arbitrage?hours=6')
    await table()
    expect(within(conclusions()).getByText('套利频率').nextElementSibling).toHaveTextContent('8.0 次/h')
    expect(screen.getByRole('radio', { name: '6 小时' })).toBeChecked()
  })

  it('applies a condition as soon as it is chosen and writes it to the address; there is no draft [E-A7-12→M64]', async () => {
    const user = userEvent.setup()
    const reads = serveArbitrage()
    const { router } = await renderArbitrage()
    await table()

    await user.selectOptions(screen.getByRole('combobox', { name: '交易对' }), 'ETH-USDT')
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ symbol: 'ETH-USDT' })
    })
    await waitFor(() => {
      expect(reads.at(-1)?.get('symbol')).toBe('ETH-USDT')
    })
    expect(screen.queryByRole('button', { name: '查询' })).not.toBeInTheDocument()

    await user.selectOptions(screen.getByRole('combobox', { name: '最小净价差' }), '0.2')
    await waitFor(() => {
      expect(reads.at(-1)?.get('minSpreadPct')).toBe('0.2')
    })
    expect(router.state.location.search).toMatchObject({ symbol: 'ETH-USDT', min: '0.2' })
  })

  it('narrows to a route on both ends when one is chosen, and to a pair alone when a pair is chosen [E-A7-13→M64]', async () => {
    const user = userEvent.setup()
    const reads = serveArbitrage()
    const { router } = await renderArbitrage('/arbitrage?exchange=Bybit&hours=72')
    await waitFor(() => {
      expect(reads.at(-1)?.get('exchange')).toBe('bybit')
    })
    await table()

    await user.click(
      within(screen.getByRole('list', { name: '活跃路线' })).getByRole('button', { name: /OKX → Binance/ }),
    )
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ buy: 'okx', sell: 'binance', hours: '72' })
    })
    expect(router.state.location.search).not.toHaveProperty('exchange')
    await waitFor(() => {
      expect(reads.at(-1)?.get('exchange')).toBe('okx')
    })
    // The backend filters by the buying exchange; the selling one is applied to what it returns.
    await waitFor(async () => {
      expect(within(await table()).getAllByRole('row')).toHaveLength(2)
    })
    expect(screen.getByText(/先按买入所 OKX 读取，再在读到的机会中按卖出所/)).toBeInTheDocument()
    // The backend's count is by the buying exchange alone: the count shown is the table's.
    const count = within(conclusions()).getByText('窗口内机会').nextElementSibling
    expect(count).toHaveTextContent(/^1$/)
    expect(conclusions()).toHaveTextContent(
      '已加载机会中符合全部条件的（最多加载 120 条）；后端按单一交易所与各自口径计 4 条',
    )

    await user.click(within(screen.getByRole('list', { name: '活跃交易对' })).getByRole('button', { name: /BTC-USDT/ }))
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({
        symbol: 'BTC-USDT',
        buy: 'okx',
        sell: 'binance',
        hours: '72',
      })
    })

    await user.click(screen.getByRole('button', { name: '清除条件：OKX 买入 → Binance 卖出' }))
    await waitFor(() => {
      expect(router.state.location.search).not.toHaveProperty('buy')
    })
    expect(router.state.location.search).toMatchObject({ symbol: 'BTC-USDT' })
  })

  it('shows nothing of the previous conditions while new ones are read, and fails without a snapshot [E-A7-16]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    serveArbitrage([
      () => ok(okData()),
      async () => {
        await gate.promise
        return broken()
      },
    ])
    await renderArbitrage()
    await table()

    await user.click(screen.getByRole('radio', { name: '72 小时' }))
    await waitFor(() => {
      expect(screen.queryByRole('table', { name: '套利机会' })).not.toBeInTheDocument()
    })
    expect(screen.queryByRole('region', { name: '净价差结论' })).not.toBeInTheDocument()
    gate.release()
    expect(await screen.findByText('套利机会读取失败')).toBeInTheDocument()
    expect(screen.getByText('最近读取 —')).toBeInTheDocument()
  })

  it('keeps the snapshot when a refresh of the same conditions fails, says how old it is, and offers a retry [E-A7-17]', async () => {
    const user = userEvent.setup()
    serveArbitrage([() => ok(okData()), () => broken()])
    await renderArbitrage()
    await table()

    await user.click(screen.getByRole('button', { name: '刷新' }))
    const notice = await screen.findByText(/实时事件不代表汇总已更新/)
    expect(notice).toHaveTextContent(/保留 .*读到的快照/)
    expect(within(await table()).getAllByRole('row')).toHaveLength(5)
    expect(screen.getByRole('button', { name: '重试' })).toBeEnabled()
  })

  it('goes back to plain after a later read succeeds, empty or not [E-A7-19] [FR-23→M93]', async () => {
    const user = userEvent.setup()
    serveArbitrage([() => ok(okData()), () => broken(), () => respondWith('arbitrage/opportunities.empty')])
    await renderArbitrage()
    await table()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await screen.findByText(/实时事件不代表汇总已更新/)

    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await screen.findByText('两个来源最近都没有产生机会（独立套利作业未开启）。')).toBeInTheDocument()
    expect(screen.queryByText(/实时事件不代表汇总已更新/)).not.toBeInTheDocument()
    const stats = conclusions()
    expect(within(stats).getByText('平均净价差').nextElementSibling).toHaveTextContent('—')
    expect(stats).toHaveTextContent('后端汇总：净价差平均 — · 最大 —；毛价差（独立作业，未扣成本）平均 — · 最大 —')
  })

  it('lists the opportunities as cards on a narrow screen, with the same waterfall', async () => {
    window.matchMedia = narrowScreens
    serveArbitrage()
    await renderArbitrage()
    const cards = [
      ...(await screen.findByRole('list', { name: '套利机会' })).querySelectorAll<HTMLLIElement>(':scope > li'),
    ]
    expect(cards).toHaveLength(4)
    expect(cards[0]).toHaveTextContent('BTC-USDT')
    expect(
      within(cards[1] ?? document.body).getByText('毛价差 0.60% 减估算往返成本 0.25%，净价差 0.35%'),
    ).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '套利机会' })).not.toBeInTheDocument()
  })

  it('orders by net spread when asked, and says the order on the column header', async () => {
    const user = userEvent.setup()
    serveArbitrage()
    await renderArbitrage()
    const header = within(await table()).getByRole('columnheader', { name: /净价差/ })
    expect(header).toHaveAttribute('aria-sort', 'none')
    const symbols = async (): Promise<string[]> =>
      within(await table())
        .getAllByRole('row')
        .slice(1)
        .map((row) => row.querySelector('td')?.textContent ?? '')

    await user.click(within(header).getByRole('button'))
    expect(header).toHaveAttribute('aria-sort', 'descending')
    expect(await symbols()).toEqual(['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT'])
    await user.click(within(header).getByRole('button'))
    expect(header).toHaveAttribute('aria-sort', 'ascending')
    expect(await symbols()).toEqual(['BNB-USDT', 'SOL-USDT', 'ETH-USDT', 'BTC-USDT'])
    await user.click(within(header).getByRole('button'))
    expect(header).toHaveAttribute('aria-sort', 'none')
    // Other columns do not sort.
    expect(within(await table()).getByRole('columnheader', { name: '交易对' })).not.toHaveAttribute('aria-sort')
  })

  it('says when no opportunity meets the conditions', async () => {
    serveArbitrage([() => respondWith('arbitrage/opportunities.empty')])
    await renderArbitrage('/arbitrage?symbol=DOGE-USDT')
    expect(await screen.findByText('当前条件没有匹配的套利机会。')).toBeInTheDocument()
  })
})

describe('arbitrage page · pushes', () => {
  it('subscribes on the public and the tenant topic while open, puts a matching push on top and leaves when the page does [E-A7-25] [A-R7-07→M64] [A-R7-10]', async () => {
    serveArbitrage()
    const { realtime, router } = await renderArbitrage()
    await table()
    expect(screen.getByText('实时推送未连接，每 30 秒读取一次')).toBeInTheDocument()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toEqual(expect.arrayContaining(['/topic/arbitrage', '/topic/tenant/1/arbitrage']))
    })
    expect(screen.getByText('实时推送已连接，每 60 秒核对一次汇总')).toBeInTheDocument()

    act(() => {
      realtime.deliver('/topic/tenant/1/arbitrage', pushed())
    })
    const rows = within(await table()).getAllByRole('row')
    expect(rows).toHaveLength(6)
    expect(rows[1]).toHaveTextContent('XRP-USDT')
    // An independent-job push is gross: the assumed round trip is taken off.
    expect(
      within(rows[1] ?? document.body).getByText('毛价差 0.62% 减估算往返成本 0.25%，净价差 0.37%'),
    ).toBeInTheDocument()
    expect(within(rows[1] ?? document.body).getByText('实时')).toBeInTheDocument()
    expect(screen.getByText(/^最近实时事件 10\/23/)).toBeInTheDocument()

    await router.navigate({ to: '/settings' })
    await waitFor(() => {
      expect(realtime.subscribed()).not.toContain('/topic/arbitrage')
    })
    expect(realtime.subscribed()).not.toContain('/topic/tenant/1/arbitrage')
  })

  it('reads again for a main-pipeline push without a spread, and keeps the read spread meanwhile [E-A7-08→M68] [E-A7-27→M68]', async () => {
    const reads = serveArbitrage()
    const { realtime } = await renderArbitrage()
    await table()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/arbitrage')
    })
    const before = reads.length
    act(() => {
      // A main-pipeline alert written without its spread has none in the push (FR-38): the read BTC-USDT row, and one not read yet.
      realtime.deliver(
        '/topic/arbitrage',
        pushed({
          symbol: 'BTC-USDT',
          detectedAt: Date.parse('2026-10-23T09:58:00Z'),
          lowExchange: 'okx',
          highExchange: 'binance',
          sourceType: 'mainline_alert',
          sourceLabel: '主链实时套利预警',
          spreadPct: undefined,
        }),
      )
      realtime.deliver('/topic/arbitrage', pushed({ sourceType: 'mainline_alert', spreadPct: undefined }))
    })
    const rows = within(await table()).getAllByRole('row')
    expect(rows).toHaveLength(6)
    expect(rows[1]).toHaveTextContent('XRP-USDT')
    expect(within(rows[1] ?? document.body).getByText('推送未带价差，以读取为准')).toBeInTheDocument()
    expect(
      within(rows[2] ?? document.body).getByText('毛价差 0.67% 减往返成本 0.25%，净价差 0.42%'),
    ).toBeInTheDocument()
    expect(within(rows[2] ?? document.body).getByText('实时')).toBeInTheDocument()
    await waitFor(() => {
      expect(reads.length).toBeGreaterThan(before)
    })
  })

  it('says when the link drops that it reads on a timer instead [E-A7-31]', async () => {
    serveArbitrage()
    const { realtime } = await renderArbitrage()
    await table()
    act(() => {
      realtime.connect()
    })
    expect(await screen.findByText('实时推送已连接，每 60 秒核对一次汇总')).toBeInTheDocument()
    act(() => {
      realtime.drop()
    })
    expect(await screen.findByText('实时推送未连接，每 30 秒读取一次')).toBeInTheDocument()
  })

  it('drops a push that does not meet the conditions or has no finite spread [E-A7-05]', async () => {
    serveArbitrage()
    const { realtime } = await renderArbitrage('/arbitrage?symbol=BTC-USDT')
    await table()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/arbitrage')
    })
    act(() => {
      realtime.deliver('/topic/arbitrage', pushed())
      realtime.deliver('/topic/arbitrage', pushed({ symbol: 'BTC-USDT', spreadPct: 'Infinity' }))
    })
    expect(within(await table()).getAllByRole('row')).toHaveLength(2)
    expect(screen.getByText('最近实时事件 暂无')).toBeInTheDocument()
  })

  it('applies a push that arrives while a read is under way once it lands, over the read copy [E-A7-27→M68] [E-A7-18]', async () => {
    const gate = deferred()
    serveArbitrage([
      async () => {
        await gate.promise
        return ok(okData())
      },
    ])
    const { realtime } = await renderArbitrage()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/arbitrage')
    })
    act(() => {
      // The same opportunity as the read BTC-USDT row, with a larger net spread.
      realtime.deliver(
        '/topic/arbitrage',
        pushed({
          symbol: 'BTC-USDT',
          detectedAt: Date.parse('2026-10-23T09:58:00Z'),
          sourceType: 'mainline_alert',
          spreadPct: 0.02,
          lowExchange: 'okx',
          highExchange: 'binance',
        }),
      )
    })
    gate.release()
    const rows = within(await table()).getAllByRole('row')
    expect(rows).toHaveLength(5)
    expect(within(rows[1] ?? document.body).getByText('净价差 2.00%')).toBeInTheDocument()
    // The push is not a read: the snapshot's age is the read's own.
    expect(screen.getByText(/^最近读取 刚刚$/)).toBeInTheDocument()
  })

  it('drops pushes taken under the previous conditions [E-A7-29]', async () => {
    const user = userEvent.setup()
    serveArbitrage()
    const { realtime } = await renderArbitrage()
    await table()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/arbitrage')
    })
    act(() => {
      realtime.deliver('/topic/arbitrage', pushed())
    })
    expect(within(await table()).getAllByRole('row')).toHaveLength(6)

    await user.click(screen.getByRole('radio', { name: '72 小时' }))
    await waitFor(async () => {
      expect(within(await table()).getAllByRole('row')).toHaveLength(5)
    })
    expect(screen.queryByText('XRP-USDT')).not.toBeInTheDocument()
  })
})

describe('arbitrage page · an account that may not read it', () => {
  it('hides everything, subscribes to nothing and is not polled, until a read succeeds [E-A7-20] [E-A7-21] [E-A7-22] [E-A7-23]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const user = userEvent.setup()
    const reads = serveArbitrage([() => refused(403), () => broken(), () => ok(okData())])
    const { realtime } = await renderArbitrage()
    expect(await screen.findByText('当前账号无权查看套利机会')).toBeInTheDocument()
    act(() => {
      realtime.connect()
    })
    expect(screen.queryByRole('table', { name: '套利机会' })).not.toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '净价差结论' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '重试' })).not.toBeInTheDocument()
    expect(realtime.subscribed()).not.toContain('/topic/arbitrage')
    expect(realtime.deliver('/topic/arbitrage', pushed())).toBe(false)
    expect(screen.getByText('最近实时事件 暂无')).toBeInTheDocument()

    act(() => {
      vi.advanceTimersByTime(120_000)
    })
    expect(reads).toHaveLength(1)

    // Another failure is not a permission: the page stays refused.
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(reads).toHaveLength(2)
    })
    expect(screen.getByText('当前账号无权查看套利机会')).toBeInTheDocument()
    expect(screen.queryByText('套利机会读取失败')).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await table()).toBeInTheDocument()
    expect(screen.queryByText('当前账号无权查看套利机会')).not.toBeInTheDocument()
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/arbitrage')
    })
  })

  it('does not bring back a refused account with the late answer of an earlier read [E-A7-24] [E-A7-26]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    serveArbitrage([
      async () => {
        await gate.promise
        return ok(okData())
      },
      () => refused(401),
    ])
    await renderArbitrage()
    await user.click(screen.getByRole('radio', { name: '72 小时' }))
    expect(await screen.findByText('当前账号无权查看套利机会')).toBeInTheDocument()
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(screen.getByText('当前账号无权查看套利机会')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '套利机会' })).not.toBeInTheDocument()
  })
})
