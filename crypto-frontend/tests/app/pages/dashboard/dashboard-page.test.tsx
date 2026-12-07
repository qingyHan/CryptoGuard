import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'

import type { SampleName } from '@test/fixtures/samples'
import { measureSnapshot } from '@test/fixtures/dq-control'
import { isBacklogRound, isTotalRead } from '@test/fixtures/alert-totals'
import { answerTotal } from '@test/msw/alert-totals'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { fakeRealtime } from '@test/realtime'
import { renderRoute } from '@test/render-route'

// The shell and the dashboard are lazy chunks; load them up front so the first test does not pay for
// transforming them inside its own time budget.
beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/app/shell/AccountMenu'), import('@/pages/dashboard')])
}, 30_000)

afterEach(() => {
  vi.useRealTimers()
})

type Answer = SampleName | ((request: Request) => Response | Promise<Response>)

interface Answers {
  overview: Answer
  latency: Answer
  sources: Answer
  quality: Answer
  incident: Answer
  remediation: Answer
  qualityTrend: Answer
  coverageTrend: Answer
  backlog: Answer
  unread: Answer
  latest: Answer
}

const HEALTHY: Answers = {
  overview: 'monitor/overview.ok',
  latency: 'monitor/latency.ok',
  sources: 'monitor/sources.degraded',
  quality: 'monitor/dq.ok',
  incident: 'monitor/incident.watch',
  remediation: 'monitor/remediation.none',
  qualityTrend: 'monitor/dq-trend.ok',
  coverageTrend: 'monitor/sources-trend.ok',
  backlog: (request) => answerTotal(request),
  unread: 'alerts/unread-count.ok',
  latest: 'alerts/latest.ok',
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

/** Moves the clock on in 10-second steps, letting each read answer before the next tick. */
const pass = (steps: number): Promise<void> =>
  Array.from({ length: steps }).reduce<Promise<void>>(async (previous) => {
    await previous
    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
  }, Promise.resolve())

const KEYS: readonly Exclude<keyof Answers, 'backlog' | 'latest'>[] = [
  'overview',
  'latency',
  'sources',
  'quality',
  'incident',
  'remediation',
  'qualityTrend',
  'coverageTrend',
  'unread',
]

const PATHS: Readonly<Record<Exclude<keyof Answers, 'backlog' | 'latest'>, string>> = {
  overview: '/api/monitor/overview',
  latency: '/api/monitor/latency',
  sources: '/api/monitor/sources',
  quality: '/api/monitor/dq',
  incident: '/api/monitor/dq/incident',
  remediation: '/api/monitor/dq/remediation',
  qualityTrend: '/api/monitor/dq/trend',
  coverageTrend: '/api/monitor/sources/trend',
  unread: '/api/alerts/unread/count',
}

/**
 * Serves the dashboard: each read answers with its sample, or with what `overrides` says (a sample
 * name or a function; a list answers successive reads in turn, the last repeating). Counts the reads.
 */
function serveDashboard(overrides: Partial<Record<keyof Answers, Answer | Answer[]>> = {}) {
  const calls: Record<keyof Answers, number> & { kline: string[] } = {
    overview: 0,
    latency: 0,
    sources: 0,
    quality: 0,
    incident: 0,
    remediation: 0,
    qualityTrend: 0,
    coverageTrend: 0,
    backlog: 0,
    unread: 0,
    latest: 0,
    kline: [],
  }
  const handlers = KEYS.map((key) =>
    http.get(PATHS[key], ({ request }) => {
      const given = overrides[key] ?? HEALTHY[key]
      const answers = Array.isArray(given) ? given : [given]
      const answer = answers[Math.min(calls[key], answers.length - 1)] ?? HEALTHY[key]
      calls[key] += 1
      return typeof answer === 'function' ? answer(request) : respondWith(answer)
    }),
  )
  // The latest alerts and the backlog's four one-row total reads share the list endpoint; the backlog
  // is counted once per refresh (its unfiltered read) and each refresh's four reads get the same answer.
  let backlogReads = 0
  const answerFrom = (key: 'backlog' | 'latest', index: number, request: Request): Response | Promise<Response> => {
    const given = overrides[key] ?? HEALTHY[key]
    const answers = Array.isArray(given) ? given : [given]
    const answer = answers[Math.min(index, answers.length - 1)] ?? HEALTHY[key]
    return typeof answer === 'function' ? answer(request) : respondWith(answer)
  }
  const alertList = http.get('/api/alerts', ({ request }) => {
    const search = new URL(request.url).searchParams
    if (!isTotalRead(search)) {
      calls.latest += 1
      return answerFrom('latest', calls.latest - 1, request)
    }
    if (isBacklogRound(search)) calls.backlog += 1
    backlogReads += 1
    return answerFrom('backlog', Math.floor((backlogReads - 1) / 4), request)
  })
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/market/kline', ({ request }) => {
      const url = new URL(request.url)
      calls.kline.push(`${url.searchParams.get('symbol') ?? ''} ${url.searchParams.get('interval') ?? ''}`)
      return respondWith('market/kline.btc')
    }),
    ...handlers,
    alertList,
  )
  return calls
}

async function renderDashboard(path = '/dashboard') {
  const realtime = fakeRealtime()
  const rendered = await renderRoute({ history: [path], platform: { realtime: realtime.open } })
  await screen.findByRole('heading', { name: '运行总览', level: 1 })
  return { ...rendered, realtime }
}

const region = (name: string): HTMLElement => screen.getByRole('region', { name })

describe('dashboard · the answer first', () => {
  it('names what needs attention, each criterion linking to where it is shown in full [B-D7-01]', async () => {
    serveDashboard()
    await renderDashboard()

    // Two critical alerts put it first.
    expect(await screen.findByRole('heading', { name: '有问题需要立即处理', level: 2 })).toBeInTheDocument()
    // Each criterion comes from an independent read; alerts settling does not settle quality.
    await waitFor(() => {
      const criteria = within(screen.getByRole('list', { name: '判据' })).getAllByRole('link')
      expect(criteria.map((link) => link.getAttribute('aria-label'))).toEqual([
        '数据链路：链路通畅，229 条/秒',
        '数据质量：观察中，质量分 97.5%',
        '行情源：9 个交易对覆盖不足，3 / 3 个交易所在线',
        '待处理预警：9 条待处理，严重 2，高 3',
      ])
      expect(criteria[0]).toHaveAttribute('href', '#dashboard-pipeline')
    })
    expect(screen.getByText('数据质量观察中，9 个交易对覆盖不足，9 条预警待处理')).toBeInTheDocument()
  })
})

describe('dashboard · each source on its own', () => {
  it('names a source that failed, keeps the rest, and drops the notice once it recovers [B-D7-02] [B-D7-11]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    serveDashboard({ overview: ['monitor/unavailable', 'monitor/overview.ok'] })
    await renderDashboard()

    const notice = await screen.findByText(/数据管道。其余数据照常显示/)
    expect(notice).toBeInTheDocument()
    expect(screen.queryByText(/服务内部错误/)).not.toBeInTheDocument()
    expect(within(region('数据管道')).getAllByText('暂不可用')).toHaveLength(3)
    expect(await within(region('数据质量')).findByText('观察中')).toBeInTheDocument()

    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    await waitFor(() => {
      expect(screen.queryByText(/其余数据照常显示/)).not.toBeInTheDocument()
    })
    expect(within(region('数据管道')).getByText('作业 7 / 7')).toBeInTheDocument()
  })

  it('reads quality and sources even when the pipeline overview fails, and marks a refused read [B-D7-03]', async () => {
    serveDashboard({ overview: 'monitor/unavailable', quality: 'admin/forbidden' })
    await renderDashboard()

    expect(await screen.findByText(/数据管道、数据质量（无权访问）。/)).toBeInTheDocument()
    expect(within(region('数据管道')).getByText('3 / 3 个交易所在线')).toBeInTheDocument()
    const quality = region('数据质量')
    expect(await within(quality).findByText('观察中')).toBeInTheDocument()
    expect(within(quality).getByText('质量分').nextElementSibling).toHaveTextContent('—')
  })

  it('shows an empty trend as empty, keeps a trend whose refresh failed, and drops one that is refused [B-D7-04] [B-D7-07→M39]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    serveDashboard({
      qualityTrend: ['monitor/dq-trend.ok', 'monitor/unavailable'],
      coverageTrend: ['monitor/trend.empty', 'admin/forbidden'],
    })
    await renderDashboard()
    const quality = region('数据质量')
    expect(await within(quality).findByRole('figure', { name: '质量分趋势' })).toBeInTheDocument()
    expect(await within(quality).findByText('最近一小时没有数据')).toBeInTheDocument()

    await act(async () => {
      vi.advanceTimersByTime(30_000)
    })

    expect(await screen.findByText(/质量趋势、覆盖率趋势（无权访问）/)).toBeInTheDocument()
    expect(within(quality).getByRole('figure', { name: '质量分趋势' })).toBeInTheDocument()
    expect(within(quality).getByText('源覆盖率趋势暂不可用')).toBeInTheDocument()
  })

  it('shows the end-to-end latency, an unmeasured figure as such and the alert figure’s scope', async () => {
    serveDashboard()
    await renderDashboard()
    const fused = (await screen.findByText('4.1 s')).parentElement
    const alert = (await screen.findByText('17.0 s')).parentElement
    expect(fused).toHaveTextContent('交易所 → 融合价 4.1 s P95')
    expect(fused?.closest('li')).toHaveTextContent('采集')
    expect(alert).toHaveTextContent('交易所 → 预警 17.0 s P95')
    expect(alert?.closest('li')).toHaveTextContent('条待处理')
    const scope = screen.getByLabelText('样本：预警延迟采样范围')
    expect(scope.closest('li')).toBe(alert?.closest('li'))
    expect(scope.closest('details')).toHaveTextContent('只含应答的 API 实例最近 6 条预警')
  })

  it('says a latency the backend has not measured is not collected, not instant', async () => {
    serveDashboard({ latency: 'monitor/latency.unmeasured' })
    await renderDashboard()
    const pipeline = within(region('数据管道'))
    const fused = await pipeline.findByText('交易所 → 融合价')
    const alert = await pipeline.findByText('交易所 → 预警')
    await waitFor(() => {
      expect(fused).toHaveTextContent('交易所 → 融合价 未采集')
    })
    expect(alert).toHaveTextContent('交易所 → 预警 未采集')
    expect(alert).not.toHaveTextContent('最近')
  })

  it('says the whole page is unavailable only when every source failed, and reads again on retry [B-D7-11]', async () => {
    const user = userEvent.setup()
    const calls = serveDashboard({
      overview: [failing, 'monitor/overview.ok'],
      latency: failing,
      sources: failing,
      quality: failing,
      incident: failing,
      remediation: failing,
      qualityTrend: failing,
      coverageTrend: failing,
      backlog: failing,
      unread: failing,
      latest: failing,
    })
    server.use(http.get('/api/market/price', failing), http.get('/api/market/kline', failing))
    await renderDashboard()

    const error = await screen.findByRole('alert')
    expect(error).toHaveTextContent('运行总览的数据源均不可用')
    await user.click(within(error).getByRole('button', { name: '重试' }))

    expect(await screen.findByText('作业 7 / 7')).toBeInTheDocument()
    expect(calls.overview).toBe(2)
  })

  it('stops at unmount: a read still in flight is cancelled, its late answer reaches nothing, and nothing is asked again [B-D7-05]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'], shouldAdvanceTime: true })
    const gate = deferred()
    const calls = serveDashboard({
      overview: async () => {
        await gate.promise
        return respondWith('monitor/overview.ok')
      },
    })
    const { unmount, queryClient } = await renderDashboard()
    await waitFor(() => {
      expect(calls.overview).toBe(1)
    })

    unmount()
    gate.release()
    await act(async () => {
      vi.advanceTimersByTime(60_000)
    })

    const overview = queryClient.getQueryCache().find({ queryKey: ['monitor', 'pipeline'] })
    expect(overview?.state.data).toBeUndefined()
    expect(calls.overview).toBe(1)
    expect(calls.backlog).toBe(1)
  })
})

describe('dashboard · reading and refreshing', () => {
  it('asks again on its own schedule: monitoring every 10 s, trends and alerts every 30 s, never twice at once [B-D7-06] [B-D7-09→M39] [A-R7-25→M39]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const gate = deferred()
    const calls = serveDashboard({
      qualityTrend: async () => {
        await gate.promise
        return respondWith('monitor/dq-trend.ok')
      },
    })
    await renderDashboard()
    await waitFor(() => {
      expect(calls.backlog).toBe(1)
    })

    await pass(2)
    expect(calls.overview).toBe(3)
    expect(calls.backlog).toBe(1)

    await pass(7)
    // The trend read still hangs: it is not asked again on top of itself.
    expect(calls.qualityTrend).toBe(1)
    expect(calls.backlog).toBe(4)
    expect(calls.coverageTrend).toBe(4)
    // Candles follow their own 30-second rhythm, link or no link.
    expect(calls.kline).toHaveLength(4)
    gate.release()
  })

  it('keeps the last counts when a refresh of the alert backlog is unreadable, and says so [B-D7-08]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    serveDashboard({
      backlog: [
        (request) => answerTotal(request),
        () => HttpResponse.json({ code: 200, message: 'Success', data: { total: -1, records: [] } }),
      ],
    })
    await renderDashboard()
    const alerts = region('先处理')
    expect(await within(alerts).findByText('9')).toBeInTheDocument()

    await act(async () => {
      vi.advanceTimersByTime(30_000)
    })

    expect(await screen.findByText(/预警统计。其余数据照常显示/)).toBeInTheDocument()
    expect(within(alerts).getByText('9')).toBeInTheDocument()
  })

  it('shows a pushed price on the next frame without animating it, keeping the day’s change from the market list [B-D7-10] [B-D7-17→M39] [A-R7-23→M39]', async () => {
    serveDashboard()
    const { realtime } = await renderDashboard()
    const bitcoin = screen.getByRole('article', { name: 'BTC 融合行情' })
    expect(await within(bitcoin).findByText('67,412.50')).toBeInTheDocument()
    expect(within(bitcoin).getByText('+0.82%')).toBeInTheDocument()

    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/price/BTC-USDT')
    })
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        stdSymbol: 'BTC-USDT',
        fusedPrice: 67_500,
        timestamp: '2026-10-18T02:06:00Z',
        sourcePrices: { binance: 67_501, okx: 67_499 },
        sourceTrust: { binance: 1, okx: 1 },
        sourceRollingTrust: { binance: {}, okx: {} },
      })
    })

    // Pushes reach the page on the next animation frame, and the number is shown as it is, not counted up.
    await act(() => new Promise<void>((resolve) => requestAnimationFrame(() => resolve())))
    expect(within(bitcoin).getByText('67,500.00')).toBeInTheDocument()
    expect(within(bitcoin).queryByText(/^67,4\d\d\.\d\d$/)).not.toBeInTheDocument()
    expect(within(bitcoin).getByText('+0.82%')).toBeInTheDocument()
  })

  it('says a price is unavailable instead of showing a number it does not have [B-D7-12]', async () => {
    serveDashboard()
    server.use(http.get('/api/market/price', () => respondWith('market/price.not-found')))
    await renderDashboard()

    const bitcoin = screen.getByRole('article', { name: 'BTC 融合行情' })
    expect(await within(bitcoin).findByText('报价暂不可用')).toBeInTheDocument()
    expect(within(bitcoin).queryByText(/\d,\d{3}\.\d{2}/)).not.toBeInTheDocument()
  })

  it('shows whole-store alert counts and the latest alerts, marking those unread, with no link to a page that does not exist yet [B-D7-13→M39] [B-D7-15→M39]', async () => {
    serveDashboard()
    await renderDashboard()
    const alerts = region('先处理')

    expect(await within(alerts).findByText('9')).toBeInTheDocument()
    const count = (term: string) => within(alerts).getByText(term, { selector: 'dt' }).nextElementSibling
    expect(count('严重')).toHaveTextContent('2')
    expect(count('高')).toHaveTextContent('3')
    expect(count('未读')).toHaveTextContent('12')
    const items = within(within(alerts).getByRole('list', { name: '最新预警' })).getAllByRole('listitem')
    expect(items).toHaveLength(2)
    expect(items[0]).toHaveTextContent('巨鲸交易SOL-USDT未读')
    expect(items[1]).toHaveTextContent('RSI 超卖BTC-USDT')
    expect(items[1]).not.toHaveTextContent('未读')
    expect(within(alerts).queryByRole('link', { name: /查看全部/ })).not.toBeInTheDocument()
    expect(screen.queryByText(/耗时/)).not.toBeInTheDocument()
  })

  it('gives each station at most two lines under its name, folding the jobs that did not run away', async () => {
    serveDashboard({ overview: 'monitor/overview.flink-short' })
    await renderDashboard()
    const pipeline = region('数据管道')
    const flink = await within(pipeline).findByTitle(/项未运行$/)
    expect(flink).toHaveAccessibleName(/^\d+ 项未运行$/)
    expect(within(pipeline).getByText('1m K 线输出 4.2 条/秒')).toBeVisible()
    // Folded: the names are there for the asking, not on the station's line.
    const more = flink.closest('details')
    expect(more).not.toHaveAttribute('open')
    await userEvent.click(flink)
    expect(more).toHaveAttribute('open')
    expect(within(more ?? pipeline).getByText(/^未运行：/)).toBeVisible()
    // The second line says in words how fresh each stage is.
    expect(within(pipeline).getByText(/^最近消息 /)).toBeVisible()
    expect(within(pipeline).getByText(/^检查点 /)).toBeVisible()
    expect(within(pipeline).getByText(/^最近写入 /)).toBeVisible()
    const scope = within(pipeline).getByTitle('ClickHouse 写入观测范围')
    expect(scope).toHaveAccessibleName('ClickHouse 写入观测范围')
    const scopeDetails = scope.closest('details')
    expect(scopeDetails).not.toHaveAttribute('open')
    await userEvent.click(scope)
    expect(scopeDetails).toHaveAttribute('open')
    expect(within(scopeDetails ?? pipeline).getByText('ads_dq_event_quarantine')).toBeVisible()
    expect(within(scopeDetails ?? pipeline).getByText(/不是全库写入吞吐/)).toBeVisible()
    // The collector names its exchanges and how many pairs have enough of them.
    const exchanges = within(within(pipeline).getByRole('list', { name: '交易所' })).getAllByRole('listitem')
    expect(exchanges.map((item) => item.textContent)).toEqual(['Binance：在线', 'Bybit：在线', 'OKX：在线'])
    expect(within(pipeline).getByText(/个交易对来源充足$/)).toBeVisible()
  })

  it.each([
    [undefined, 5, '1m K 线输出速率未知'],
    ['FLINK_KLINE_1M_OUTPUT_OBSERVATIONS', 0, '1m K 线输出 0.0 条/秒'],
  ])('shows the Flink output rate for scope %s and value %s', async (observationScope, recordsPerSecond, text) => {
    serveDashboard({
      overview: () => HttpResponse.json({ flink: { status: 'RUNNING', observationScope, recordsPerSecond } }),
    })
    await renderDashboard()

    expect(await within(region('数据管道')).findByText(text)).toBeVisible()
  })

  it('says a pipeline stage it cannot read is unknown, not failed [B-D7-13→M39]', async () => {
    serveDashboard({ overview: () => HttpResponse.json({ timestamp: 1, status: 'STARTING' }) })
    await renderDashboard()
    const pipeline = region('数据管道')

    await within(pipeline).findByText('3 / 3 个交易所在线')
    expect(within(pipeline).getAllByText('状态未知')).toHaveLength(3)
    expect(within(pipeline).queryByText('故障')).not.toBeInTheDocument()
  })

  it('keeps the chosen coin and interval in the address, and opens a linked view as it was', async () => {
    const user = userEvent.setup()
    const calls = serveDashboard()
    const { router, unmount } = await renderDashboard()
    await user.click(screen.getByRole('radio', { name: 'ETH' }))
    await user.click(screen.getByRole('radio', { name: '1 小时' }))
    expect(router.state.location.search).toEqual({ symbol: 'ETH-USDT', interval: '1h' })
    unmount()

    calls.kline.length = 0
    await renderDashboard('/dashboard?symbol=ETH-USDT&interval=1h')
    expect(screen.getByRole('radio', { name: 'ETH' })).toBeChecked()
    expect(screen.getByRole('radio', { name: '1 小时' })).toBeChecked()
    await waitFor(() => {
      expect(calls.kline).toEqual(['ETH-USDT 1h'])
    })
  })

  it('falls back to Bitcoin and one minute for a coin or interval it does not offer', async () => {
    const calls = serveDashboard()
    await renderDashboard('/dashboard?symbol=DOGE-USDT&interval=4h')
    expect(screen.getByRole('radio', { name: 'BTC' })).toBeChecked()
    expect(screen.getByRole('radio', { name: '1 分钟' })).toBeChecked()
    await waitFor(() => {
      expect(calls.kline).toEqual(['BTC-USDT 1m'])
    })
  })

  it('reads the candles of the chosen coin and interval [B-D7-14]', async () => {
    const user = userEvent.setup()
    const calls = serveDashboard()
    await renderDashboard()
    await waitFor(() => {
      expect(calls.kline).toContain('BTC-USDT 1m')
    })

    await user.click(screen.getByRole('radio', { name: '5 分钟' }))
    await user.click(screen.getByRole('radio', { name: 'ETH' }))

    await waitFor(() => {
      expect(calls.kline).toEqual(expect.arrayContaining(['BTC-USDT 5m', 'ETH-USDT 5m']))
    })
  })

  it('says why quality is at risk in words, without the backend’s field names [B-D7-16]', async () => {
    serveDashboard()
    await renderDashboard()
    const quality = region('数据质量')

    expect(await within(quality).findByText('行情源降级，覆盖率 30.8%，9 个交易对降级')).toBeInTheDocument()
    expect(within(quality).getByText('需要人工确认')).toBeInTheDocument()
    expect(await within(quality).findByText('未触发')).toBeInTheDocument()
    expect(quality.textContent).not.toMatch(/sourceHealth|degradedSymbols|releaseGate/)
  })

  it.each([
    ['monitor/incident.mitigating', '处置中', true],
    ['monitor/incident.recovering', '恢复中', false],
  ] as const)(
    'shows the incident lifecycle from %s and keeps operator action separate',
    async (incident, lifecycle, needsAction) => {
      serveDashboard({ incident })
      await renderDashboard()
      const quality = within(region('数据质量'))

      expect(await quality.findByText(lifecycle)).toBeInTheDocument()
      expect(quality.queryByText('生命周期未知')).not.toBeInTheDocument()
      expect(quality.queryAllByText('需要人工确认')).toHaveLength(needsAction ? 1 : 0)
    },
  )

  it('does not call quality fine when the incident cannot be read [B-D7-10] [B-D7-16]', async () => {
    serveDashboard({ incident: () => HttpResponse.json({ code: 200, message: 'Success', data: { status: 'NEW' } }) })
    await renderDashboard()

    expect(await within(region('数据质量')).findByText('状态待确认')).toBeInTheDocument()
  })

  it('shows each measure scope and deadline, keeping diagnostic symbols separate from the suppression targets', async () => {
    const issuedAt = Date.now() - 60_000
    const firstExpiry = issuedAt + 180_000
    const secondExpiry = issuedAt + 300_000
    serveDashboard({
      remediation: () =>
        HttpResponse.json({
          code: 200,
          data: measureSnapshot(
            [
              {
                kind: 'SUPPRESS_SYMBOLS',
                exchange: 'BINANCE',
                suppressedSymbols: ['BTC-USDT'],
                issuedAt,
                expireAt: firstExpiry,
              },
              {
                kind: 'REDUCE_LOAD',
                exchange: '',
                suppressedSymbols: [],
                issuedAt: issuedAt + 30_000,
                expireAt: secondExpiry,
              },
            ],
            {
              impactedSymbols: [{ std_symbol: 'ETH-USDT', rejected_count: 7 }],
              evidence: { pressure: 'ACTIVE', targets: 'UNAVAILABLE', exchange: 'BINANCE' },
            },
          ),
        }),
    })
    await renderDashboard()
    const quality = region('数据质量')
    const measures = await within(quality).findByRole('list', { name: '逐项处置期限' })
    expect(measures).toHaveTextContent('Binance · 抑制交易对 BTC-USDT')
    expect(measures).toHaveTextContent('各交易所 · 全局降载')
    expect(measures).not.toHaveTextContent('ETH-USDT')
    for (const expiry of [firstExpiry, secondExpiry])
      expect(measures.querySelector(`time[datetime="${new Date(expiry).toISOString()}"]`)).toBeInTheDocument()
    expect(within(quality).getByText(/观测到 ETH-USDT/)).toBeInTheDocument()
    expect(within(quality).getByText('处置证据待核对；已有措施按各自原定期限到期。')).toBeInTheDocument()
  })

  it('keeps an expired cached plan explicitly pending execution verification after refresh fails', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const expireAt = Date.now() - 1000
    serveDashboard({
      remediation: [
        () =>
          HttpResponse.json({
            code: 200,
            data: measureSnapshot([
              {
                kind: 'SUPPRESS_SYMBOLS',
                exchange: 'BINANCE',
                suppressedSymbols: ['BTC-USDT'],
                issuedAt: expireAt - 60_000,
                expireAt,
              },
            ]),
          }),
        failing,
      ],
    })
    await renderDashboard()
    const quality = region('数据质量')
    expect(await within(quality).findByText(/期限已过，等待执行核对/)).toBeInTheDocument()
    await act(async () => {
      vi.advanceTimersByTime(10_000)
    })
    expect(await screen.findByText(/自动处置。其余数据照常显示/)).toBeInTheDocument()
    expect(within(quality).getByText(/期限已过，等待执行核对/)).toBeInTheDocument()
    expect(quality).not.toHaveTextContent('0秒后到期')
  })
})
