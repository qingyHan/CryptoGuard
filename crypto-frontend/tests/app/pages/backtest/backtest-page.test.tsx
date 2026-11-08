import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest'
import 'vitest-canvas-mock'

import { sample, type SampleName } from '@test/fixtures/samples'
import { respondWith, runTagsFor } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/backtest'), import('@/pages/paper-trading')])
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
})

const RUN = 'ec38359978774842b42aed75f317fb72'
const OTHER = 'be968100b8ca4b9d9a0a3a3a3a3a3a3a'
const JOB = '0a1b2c3d4e5f60718293a4b5c6d7e8f9'

/** A captured job's answer for the job this page submitted, with `change` applied. */
const jobAnswer =
  (name: SampleName, change: Readonly<Record<string, unknown>> = {}): Answer =>
  () => {
    const { body } = sample(name)
    const data = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
    return HttpResponse.json({
      code: 200,
      message: 'Success',
      data: { ...(typeof data === 'object' ? data : {}), jobId: JOB, ...change },
    })
  }
/** The job that made the run the result samples answer for. */
const succeeded = jobAnswer('backtests/job.succeeded', { runId: RUN })

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

const refused = (): Response =>
  HttpResponse.json({ code: 403, message: 'Access Denied', success: false }, { status: 403 })
const broken = (): Response =>
  HttpResponse.json({ code: 500, message: '服务器内部错误', success: false }, { status: 500 })

type Answer = () => Response | Promise<Response>

interface Serve {
  catalogue?: Answer
  /** The answer to a submitted backtest. */
  submit?: Answer
  /** The answers to each read of the job, the last one repeated. */
  polls?: Answer[]
  cancel?: Answer
  recent?: Answer[]
  toPaper?: Answer
}

/** The recent runs as captured, with a second run of another id. */
const recentWithTwo = (): Response =>
  HttpResponse.json({
    code: 200,
    message: 'Success',
    data: [
      {
        runId: RUN,
        strategyType: 'MACD',
        symbol: 'BTC-USDT',
        interval: '1m',
        startTime: '2026-10-20T00:00:00',
        endTime: '2026-10-22T00:00:00',
        initialCash: 10000,
        finalCash: 9545.21,
        totalReturn: -4.54786,
        maxDrawdown: 6.263177,
        sharpeRatio: -31.308827,
        status: 'SUCCESS',
        createdAt: '2026-10-23T10:19:38',
      },
      {
        runId: OTHER,
        strategyType: 'BOLLINGER',
        symbol: 'BTC-USDT',
        interval: '1m',
        startTime: '2026-10-20T00:00:00',
        endTime: '2026-10-22T00:00:00',
        initialCash: 10000,
        finalCash: null,
        totalReturn: 2.254412,
        maxDrawdown: 1.2,
        sharpeRatio: 3.1,
        status: 'SUCCESS',
        createdAt: '2026-10-23T10:20:38',
      },
    ],
  })

/** Serves the page and records every submitted body, job read, cancel, result read and history read. */
function serveBacktest({
  catalogue = () => respondWith('backtests/strategies.ok'),
  submit = jobAnswer('backtests/job.queued'),
  polls = [succeeded],
  cancel = jobAnswer('backtests/job.cancel'),
  recent = [() => recentWithTwo()],
  toPaper = () => respondWith('paper/from-backtest'),
}: Serve = {}) {
  const calls = {
    runs: [] as unknown[],
    polls: [] as string[],
    cancels: [] as string[],
    results: [] as string[],
    recent: [] as URLSearchParams[],
    toPaper: [] as { runId: string; body: string }[],
  }
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/backtests/strategies', () => catalogue()),
    http.post('/api/backtests/jobs', async ({ request }) => {
      calls.runs.push(await request.json())
      return submit()
    }),
    http.get('/api/backtests/jobs/:jobId', ({ params }) => {
      calls.polls.push(String(params['jobId']))
      const answer = polls[Math.min(calls.polls.length - 1, polls.length - 1)]
      if (answer === undefined) throw new TypeError('No answer.')
      return answer()
    }),
    http.delete('/api/backtests/jobs/:jobId', ({ params }) => {
      calls.cancels.push(String(params['jobId']))
      return cancel()
    }),
    http.get('/api/backtests/runs/:runId', ({ params }) => {
      calls.results.push(String(params['runId']))
      return params['runId'] === RUN || params['runId'] === OTHER
        ? respondWith('backtests/result.ok')
        : respondWith('backtests/result.missing')
    }),
    http.get('/api/backtests/runs/:runId/tags', ({ params }) => runTagsFor(String(params['runId']))),
    http.post('/api/backtests/runs/:runId/paper-trading-account', async ({ request, params }) => {
      calls.toPaper.push({ runId: String(params['runId']), body: await request.text() })
      return toPaper()
    }),
    http.get('/api/paper-trading/accounts', () => respondWith('paper/accounts')),
    http.get('/api/paper-trading/accounts/:accountId', () => respondWith('paper/from-backtest')),
    http.get('/api/analysis/backtest/runs/recent', ({ request }) => {
      calls.recent.push(new URL(request.url).searchParams)
      const answer = recent[Math.min(calls.recent.length - 1, recent.length - 1)] ?? recent[0]
      if (answer === undefined) throw new TypeError('No answer.')
      return answer()
    }),
  )
  return calls
}

async function renderBacktest(path = '/backtest') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '策略回测', level: 1 })
  return rendered
}

const history = (): Promise<HTMLElement> => screen.findByRole('table', { name: '回测历史' })
const form = (): HTMLElement => {
  const button = screen.getByRole('button', { name: '开始回测' })
  const found = button.closest('form')
  if (found === null) throw new TypeError('No form.')
  return found
}

describe('backtest page · running', () => {
  it('opens with the settings and an empty result, nothing running [D-B7-21] [D-B7-29] [D-B7-30]', async () => {
    const calls = serveBacktest()
    await renderBacktest()
    expect(screen.getByRole('heading', { name: '回测参数配置' })).toBeInTheDocument()
    expect(screen.getByText(/MACD 参数/)).toBeInTheDocument()
    expect(screen.getByText(/配置参数后点击开始回测/)).toBeInTheDocument()
    expect(screen.queryByText(/回测运行中/)).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '开始回测' })).toBeEnabled()
    expect(calls.runs).toEqual([])
  })

  it('submits the settings as written, reads the job until it made its run, then opens that run [D-B7-01] [D-B7-02→M66] [D-B7-05→M87] [D-B7-30]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest()
    const { router } = await renderBacktest()
    await user.selectOptions(screen.getByRole('combobox', { name: '回测策略' }), 'BOLLINGER')
    await user.click(screen.getByRole('button', { name: '开始回测' }))

    expect(await screen.findByRole('heading', { name: '回测结果统计' })).toBeInTheDocument()
    expect(calls.runs).toEqual([
      expect.objectContaining({
        strategyType: 'BOLLINGER',
        symbol: 'BTC-USDT',
        dataSource: 'KLINE',
        engineMode: 'BAR',
        initialCash: 10000,
        feeRate: 0.001,
        positionSize: 0.95,
        strategyParams: { bollingerPeriod: 20, stdDevMultiplier: 2 },
      }),
    ])
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ run: RUN })
    })
    expect(calls.polls).toEqual([JOB])
    expect(calls.results).toEqual([RUN])
    expect(screen.getByText('Run ec383599')).toBeInTheDocument()
    expect(screen.getByText('亏损')).toBeInTheDocument()
    // How the run's data was read comes with the job that made it. The run's tags carry a 数据版本 of their
    // own, read separately, so the job's version is found by its value and checked against its label.
    expect(screen.getByText('13b0fd8ddcd47975').parentElement).toHaveTextContent('数据版本13b0fd8ddcd47975')
    expect(screen.getByText('KLINE · BAR')).toBeInTheDocument()
    // The history is read again and points the new run out.
    await waitFor(() => {
      expect(calls.recent).toHaveLength(2)
    })
    expect(within(await history()).getAllByText('刚完成')).toHaveLength(1)
  })

  it('shows the metrics in three groups with their definitions, fills and closed rounds apart [D-B7-44→M66] [D-B7-46]', async () => {
    serveBacktest()
    await renderBacktest(`/backtest?run=${RUN}`)
    const returns = await screen.findByRole('region', { name: '收益' })
    expect(returns).toHaveTextContent('总收益率▼ −4.55%')
    const risk = screen.getByRole('region', { name: '风险' })
    expect(risk).toHaveTextContent('最大回撤6.26%')
    expect(risk).toHaveTextContent('无风险利率为 0')
    const quality = screen.getByRole('region', { name: '交易质量' })
    expect(quality).toHaveTextContent('平仓回合21')
    expect(quality).toHaveTextContent('共 8 条成交')
    expect(quality).toHaveTextContent('Profit Factor0.26')
    expect(screen.getByText('8 条成交，4 个平仓回合')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: '收益曲线' })).toBeInTheDocument()
    expect(within(screen.getByRole('table', { name: '成交记录' })).getAllByRole('row')).toHaveLength(9)
  })

  it('shows what the run was made from, as the backend tagged it [FR-15→M98]', async () => {
    serveBacktest()
    await renderBacktest(`/backtest?run=${RUN}`)
    const tags = await screen.findByRole('region', { name: '运行标签' })
    expect(await within(tags).findByText('数据版本')).toBeInTheDocument()
    expect(tags).toHaveTextContent('参数哈希')
    expect(tags).toHaveTextContent('代码版本1.0.0')
    expect(tags).toHaveTextContent('手续费率0.001')
  })

  it('says when a run’s tags cannot be read, without hiding the result [FR-15→M98]', async () => {
    serveBacktest()
    server.use(
      http.get('/api/backtests/runs/:runId/tags', () =>
        HttpResponse.json({ code: 503, message: '数据服务暂不可用，请稍后重试' }, { status: 503 }),
      ),
    )
    await renderBacktest(`/backtest?run=${RUN}`)
    const tags = await screen.findByRole('region', { name: '运行标签' })
    await waitFor(() => {
      expect(tags).toHaveTextContent('运行标签读取失败：服务内部错误')
    })
    expect(screen.getByRole('region', { name: '收益' })).toBeInTheDocument()
  })

  it('calls a return that shows as 0.00% flat, and has no profit factor without a closed round', async () => {
    serveBacktest()
    const { body } = sample('backtests/result.ok')
    const data = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
    server.use(
      http.get('/api/backtests/runs/:runId', () =>
        HttpResponse.json({
          code: 200,
          message: 'Success',
          data: {
            ...(typeof data === 'object' ? data : {}),
            totalReturn: 0.001,
            totalTrades: 0,
            winningTrades: 0,
            losingTrades: 0,
            profitFactor: null,
          },
        }),
      ),
    )
    await renderBacktest(`/backtest?run=${RUN}`)
    const quality = await screen.findByRole('region', { name: '交易质量' })
    expect(quality).toHaveTextContent('Profit Factor无平仓回合')
    expect(quality).not.toHaveTextContent('无亏损回合')
    expect(quality).toHaveTextContent('回测结束时仍持有的仓位按末价平仓，计入其中')
    expect(screen.getByText('持平')).toBeInTheDocument()
    expect(screen.queryByText('盈利')).not.toBeInTheDocument()
    expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent(
      '滑点体现在成交价中，手续费从现金扣除，二者均已计入盈亏',
    )
  })

  it('keeps the initial capital the run was made with when the settings change afterwards [D-B7-14]', async () => {
    const user = userEvent.setup()
    serveBacktest()
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    // The panel's heading is there before any run; the run's code is there once it is open.
    await screen.findByText('Run ec383599')
    const cash = within(form()).getByRole('textbox', { name: '初始资金（USDT）' })
    await user.clear(cash)
    await user.type(cash, '50000')
    expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent('初始资金 $10,000.00')
  })

  it('sends nothing while the settings are wrong, and checks them at once [D-B7-15→M66]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest()
    await renderBacktest()
    const fast = screen.getByRole('textbox', { name: /快线周期/ })
    await user.clear(fast)
    await user.type(fast, '1')
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(screen.getByText('快线周期须在 2–100 之间')).toBeInTheDocument()
    expect(calls.runs).toEqual([])
  })

  it('says why the backend refused a run, in its words, and reads no result [D-B7-24→M66] [D-B7-12→M87]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest({ polls: [jobAnswer('backtests/job.failed.few-bars')] })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(
      await screen.findByText(
        /数据不足：这个策略至少需要 34 根 K 线，所选区间只读到 20 根。可加长区间或换用更短的周期。（Insufficient data for MACD Cross Strategy backtest \(need >= 34 bars, got 20\)）/,
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('回测没有完成')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '开始回测' })).toBeEnabled()
    expect(calls.results).toEqual([])
  })

  it('says a period without data plainly, from the job’s reason (FR-13)', async () => {
    const user = userEvent.setup()
    serveBacktest({ polls: [jobAnswer('backtests/job.failed.no-data')] })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByText(/所选区间没有历史数据。/)).toBeInTheDocument()
  })

  it('says why the backend did not take a run: its words for the settings, its limit on runs at once (FR-13)', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest({ submit: () => respondWith('backtests/job.refused.range') })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByText(/回测没有提交/)).toBeInTheDocument()
    expect(screen.getByText(/invalid time range: start must be < end/)).toBeInTheDocument()

    server.use(http.post('/api/backtests/jobs', () => respondWith('backtests/job.refused.limit')))
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByText(/进行中的回测已达上限，等已有的回测结束后再提交。/)).toBeInTheDocument()
    expect(calls.polls).toEqual([])
  })

  it('says a job its worker lost, and an internal failure, without the backend’s details (FR-13)', async () => {
    const user = userEvent.setup()
    serveBacktest({
      polls: [
        jobAnswer('backtests/job.failed.no-data', {
          errorCode: 10_004,
          errorMessage: 'backtest worker was lost (service restarted or stopped)',
        }),
      ],
    })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(
      await screen.findByText(/回测执行中断：服务重启或停止，这次回测没有完成。可以重新运行。/),
    ).toBeInTheDocument()
  })

  it('reads no job and no result when the submit never answered, or answered without an id [D-B7-06→M87] [D-B7-07→M87] [D-B7-26→M87]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest({ submit: () => HttpResponse.json({ code: 200, message: 'Success', data: {} }) })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByText(/后端的回答里没有可用的任务 ID，无法跟踪这次回测。/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '开始回测' })).toBeEnabled()

    server.use(http.post('/api/backtests/jobs', () => HttpResponse.error()))
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByText(/网络不可达/)).toBeInTheDocument()
    expect(calls.polls).toEqual([])
    expect(calls.results).toEqual([])
  })

  it('refuses the run as the envelope says, even with data in it [D-B7-10] [D-B7-11] [D-B7-13]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest({
      submit: () => HttpResponse.json({ code: 403, message: 'Access Denied', data: { jobId: JOB, status: 'QUEUED' } }),
    })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByText(/无权访问/)).toBeInTheDocument()
    expect(calls.polls).toEqual([])
    expect(calls.results).toEqual([])
  })

  it('runs one at a time, says which step the job is at and how long it has run [D-B7-25→M66]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = serveBacktest({
      polls: [
        // Started just now: the time shown is counted from the job's own start, not from the capture.
        () => jobAnswer('backtests/job.running', { startedAt: Date.now() })(),
        async () => {
          await gate.promise
          return succeeded()
        },
      ],
    })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByRole('button', { name: '回测运行中…' })).toBeDisabled()
    // The step is announced as it changes; the time ticking beside it is not part of it.
    const notice = await screen.findByText(/^回测运行中：正在读取历史数据。离开本页不会取消/)
    expect(notice).not.toHaveTextContent('已用')
    expect(screen.getByText(/^已用 \d+ (秒|分钟)/)).toBeInTheDocument()
    gate.release()
    expect(await screen.findByText('Run ec383599', {}, { timeout: 5000 })).toBeInTheDocument()
    expect(calls.runs).toHaveLength(1)
    expect(calls.polls.length).toBeGreaterThanOrEqual(2)
  })

  it('cancels a running job when asked, and says it made no run (FR-13)', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest({ polls: [jobAnswer('backtests/job.running')] })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    await user.click(await screen.findByRole('button', { name: '取消回测' }))
    expect(await screen.findByText(/已请求取消，将在下一个检查点停止。/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '取消回测' })).not.toBeInTheDocument()
    expect(calls.cancels).toEqual([JOB])

    server.use(http.get('/api/backtests/jobs/:jobId', jobAnswer('backtests/job.cancelled')))
    expect(await screen.findByText(/回测已取消/, {}, { timeout: 5000 })).toBeInTheDocument()
    expect(screen.getByText(/没有生成运行记录。/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '开始回测' })).toBeEnabled()
    expect(calls.results).toEqual([])
  })

  it('says a cancel came too late once the result is being saved, and opens the run it made (FR-13)', async () => {
    const user = userEvent.setup()
    serveBacktest({
      polls: [jobAnswer('backtests/job.running', { phase: 'PERSISTING' })],
      cancel: jobAnswer('backtests/job.cancel.late'),
    })
    const { router } = await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    await user.click(await screen.findByRole('button', { name: '取消回测' }))
    expect(await screen.findByText(/结果正在保存，已来不及取消，完成后照常可看。/)).toBeInTheDocument()
    server.use(http.get('/api/backtests/jobs/:jobId', succeeded))
    await waitFor(
      () => {
        expect(router.state.location.search).toMatchObject({ run: RUN })
      },
      { timeout: 5000 },
    )
  })

  it('says why a cancel was refused, and keeps reading the job (FR-13)', async () => {
    const user = userEvent.setup()
    serveBacktest({
      polls: [jobAnswer('backtests/job.running')],
      cancel: () => respondWith('backtests/job.finished'),
    })
    await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    await user.click(await screen.findByRole('button', { name: '取消回测' }))
    expect(await screen.findByText(/没有取消/)).toBeInTheDocument()
    expect(screen.getByText(/backtest job has already finished/)).toBeInTheDocument()
  })

  it('keeps reading a job whose read failed, and says so (FR-13)', async () => {
    const user = userEvent.setup()
    serveBacktest({ polls: [jobAnswer('backtests/job.running'), broken, succeeded] })
    const { router } = await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(
      await screen.findByText(/^回测任务状态读取失败：服务内部错误。会继续每 2 秒重读。/, {}, { timeout: 5000 }),
    ).toBeInTheDocument()
    await waitFor(
      () => {
        expect(router.state.location.search).toMatchObject({ run: RUN })
      },
      { timeout: 5000 },
    )
  })

  it('stops reading the job when the page is left, and reads no result afterwards [D-B7-27→M87]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = serveBacktest({
      submit: async () => {
        await gate.promise
        return jobAnswer('backtests/job.queued')()
      },
    })
    const { router } = await renderBacktest()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    await screen.findByRole('button', { name: '回测运行中…' })
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(calls.polls).toEqual([])
    expect(calls.results).toEqual([])
    expect(router.state.location.pathname).toBe('/settings')
  })

  it('says a run that is not there, or not the account’s, plainly', async () => {
    serveBacktest()
    await renderBacktest('/backtest?run=0123456789abcdef0123456789abcdef')
    expect(await screen.findByText('找不到运行 01234567：它不存在，或不属于当前账号。')).toBeInTheDocument()
  })
})

describe('backtest page · the catalogue', () => {
  it('reads the catalogue from the backend [D-B7-08]', async () => {
    let reads = 0
    serveBacktest({
      catalogue: () => {
        reads += 1
        return HttpResponse.json({ code: 200, message: 'Success', data: ['macd', 'rsi'] })
      },
    })
    await renderBacktest()
    await waitFor(() => {
      expect(screen.getByRole('option', { name: '布林带突破（后端未提供）' })).toBeDisabled()
    })
    expect(screen.getByRole('option', { name: 'MACD 金叉死叉' })).toBeEnabled()
    expect(reads).toBe(1)
  })

  it('keeps the built-in strategies when the catalogue cannot be read, says so, and reads it again on request [D-B7-20] [D-B7-19]', async () => {
    const user = userEvent.setup()
    let reads = 0
    serveBacktest({
      catalogue: () => {
        reads += 1
        return reads === 1 ? broken() : respondWith('backtests/strategies.ok')
      },
    })
    await renderBacktest()
    const note = await screen.findByText(/策略目录暂不可用，当前使用内置策略清单/)
    expect(note.tagName).toBe('OUTPUT')
    expect(screen.getByRole('option', { name: 'MACD 金叉死叉' })).toBeEnabled()
    await user.click(screen.getByRole('button', { name: '重新读取策略目录' }))
    await waitFor(() => {
      expect(screen.queryByText(/策略目录暂不可用/)).not.toBeInTheDocument()
    })
    expect(reads).toBe(2)
  })

  it('shows a catalogue that lands after the page was left when the page is opened again [D-B7-18→M66]', async () => {
    const gate = deferred()
    serveBacktest({
      catalogue: async () => {
        await gate.promise
        return HttpResponse.json({ code: 200, message: 'Success', data: ['macd'] })
      },
    })
    const { router } = await renderBacktest()
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    await act(async () => {
      await router.navigate({ to: '/backtest' })
    })
    expect(await screen.findByRole('option', { name: 'RSI 超买超卖（后端未提供）' })).toBeDisabled()
  })
})

describe('backtest page · continuing on paper', () => {
  it('continues the open run on a paper account, sending nothing but the run, and opens it [D-B7-03] [D-B7-22] [D-B7-45]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest()
    const { router } = await renderBacktest(`/backtest?run=${RUN}`)
    await screen.findByRole('heading', { name: '回测结果统计' })
    await user.click(screen.getByRole('button', { name: '在模拟盘中继续观察' }))
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/paper-trading')
    })
    expect(router.state.location.search).toEqual({ accountId: 'd9f9508c66234b12967fc72d0bf971b9' })
    expect(calls.toPaper).toEqual([{ runId: RUN, body: '' }])
    expect(await screen.findByRole('complementary', { name: '来源回测' })).toHaveTextContent('来源回测 ec3835997877')
  })

  it('asks once while the account is being made, and follows no answer once the page is left [D-B7-17] [D-B7-16]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = serveBacktest({
      toPaper: async () => {
        await gate.promise
        return respondWith('paper/from-backtest')
      },
    })
    const { router } = await renderBacktest(`/backtest?run=${RUN}`)
    await screen.findByRole('heading', { name: '回测结果统计' })
    await user.click(screen.getByRole('button', { name: '在模拟盘中继续观察' }))
    expect(await screen.findByRole('button', { name: '正在创建模拟盘…' })).toBeDisabled()
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(router.state.location.pathname).toBe('/settings')
    expect(calls.toPaper).toHaveLength(1)
  })

  it('follows no paper answer once the page is left, even with a run started meanwhile', async () => {
    const user = userEvent.setup()
    const paperGate = deferred()
    const runGate = deferred()
    serveBacktest({
      toPaper: async () => {
        await paperGate.promise
        return respondWith('paper/from-backtest')
      },
      submit: async () => {
        await runGate.promise
        return jobAnswer('backtests/job.queued')()
      },
    })
    const { router } = await renderBacktest(`/backtest?run=${RUN}`)
    await screen.findByRole('heading', { name: '回测结果统计' })
    await user.click(screen.getByRole('button', { name: '在模拟盘中继续观察' }))
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    expect(await screen.findByRole('button', { name: '回测运行中…' })).toBeDisabled()
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    paperGate.release()
    runGate.release()
    await act(async () => {
      await paperGate.promise
      await runGate.promise
    })
    expect(router.state.location.pathname).toBe('/settings')
  })

  it('says why no account was made', async () => {
    const user = userEvent.setup()
    serveBacktest({ toPaper: () => respondWith('backtests/result.missing') })
    await renderBacktest(`/backtest?run=${RUN}`)
    await screen.findByRole('heading', { name: '回测结果统计' })
    await user.click(screen.getByRole('button', { name: '在模拟盘中继续观察' }))
    expect(await screen.findByText('模拟盘账户没有创建')).toBeInTheDocument()
  })

  it('offers no paper account for a run id that cannot be one [D-B7-23→M67]', async () => {
    const calls = serveBacktest()
    await renderBacktest('/backtest?run=run-1')
    expect(await screen.findByText(/配置参数后点击开始回测/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '在模拟盘中继续观察' })).not.toBeInTheDocument()
    expect(calls.toPaper).toEqual([])
  })
})

describe('backtest page · history and comparison', () => {
  it('reads the 20 latest runs, both finished states as finished, and opens one into the address [D-B7-31] [D-B7-36→M66]', async () => {
    const user = userEvent.setup()
    const calls = serveBacktest()
    const { router } = await renderBacktest()
    const table = await history()
    expect(calls.recent[0]?.get('limit')).toBe('20')
    const rows = within(table).getAllByRole('row')
    expect(rows).toHaveLength(3)
    expect(rows[1]).toHaveTextContent('MACD 金叉死叉')
    expect(rows[1]).toHaveTextContent('完成')
    expect(rows[1]).toHaveTextContent('−4.55%')
    await user.click(within(table).getByRole('button', { name: '打开运行 be968100' }))
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ run: OTHER })
    })
    expect(await screen.findByRole('heading', { name: '回测结果统计' })).toBeInTheDocument()
    expect(within(await history()).getByRole('button', { name: '已打开运行 be968100' })).toBeDisabled()
  })

  it('keeps the runs chosen for comparison while a run was under way, when it lands', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    serveBacktest({
      polls: [
        async () => {
          await gate.promise
          return succeeded()
        },
      ],
    })
    const { router } = await renderBacktest()
    const table = await history()
    await user.click(screen.getByRole('button', { name: '开始回测' }))
    await screen.findByRole('button', { name: '回测运行中…' })
    await user.click(within(table).getByRole('checkbox', { name: `对比运行 ${RUN}` }))
    await user.click(within(table).getByRole('checkbox', { name: `对比运行 ${OTHER}` }))
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ compare: `${RUN},${OTHER}` })
    })
    gate.release()
    await waitFor(
      () => {
        expect(router.state.location.search).toMatchObject({ run: RUN, compare: `${RUN},${OTHER}` })
      },
      { timeout: 5000 },
    )
  })

  it('compares runs side by side, judging no unknown figure, and unchecks one on a second click [D-B7-41]', async () => {
    const user = userEvent.setup()
    serveBacktest()
    const { router } = await renderBacktest()
    const table = await history()
    await user.click(within(table).getByRole('checkbox', { name: `对比运行 ${RUN}` }))
    expect(screen.getByText('再勾选至少一次运行即可对比。')).toBeInTheDocument()
    await user.click(within(table).getByRole('checkbox', { name: `对比运行 ${OTHER}` }))
    const compare = await screen.findByRole('region', { name: '运行对比' })
    expect(compare).toHaveTextContent('运行对比：ec383599 vs be968100')
    const finalRow = within(compare).getByRole('row', { name: /最终资金/ })
    expect(finalRow).toHaveTextContent('—（较 ec383599 —）')
    const returnRow = within(compare).getByRole('row', { name: /总收益率/ })
    expect(returnRow).toHaveTextContent('+2.25%（较 ec383599 +6.80）')
    expect(router.state.location.search).toMatchObject({ compare: `${RUN},${OTHER}` })
    await user.click(within(table).getByRole('checkbox', { name: `对比运行 ${OTHER}` }))
    expect(screen.queryByRole('region', { name: '运行对比' })).not.toBeInTheDocument()
  })

  it('compares only runs the history lists, and nothing once a refresh fails [D-B7-35] [D-B7-37→M66]', async () => {
    const calls = serveBacktest({ recent: [() => recentWithTwo(), () => broken()] })
    const { queryClient } = await renderBacktest(`/backtest?compare=${RUN},${OTHER},${'f'.repeat(32)}`)
    expect(await screen.findByRole('region', { name: '运行对比' })).toHaveTextContent('运行对比：ec383599 vs be968100')
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['execution', 'recent-runs'] })
    })
    expect(
      await screen.findByText(/最近一次刷新失败（服务内部错误），显示的是之前读到的历史，暂不能对比/),
    ).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '运行对比' })).not.toBeInTheDocument()
    expect(within(await history()).getAllByRole('row')).toHaveLength(3)
    expect(calls.recent).toHaveLength(2)
  })

  it('names a history it cannot read, and says when there is none [D-B7-38] [D-B7-47]', async () => {
    serveBacktest({ recent: [() => HttpResponse.json({ code: 200, message: 'Success', data: { records: [] } })] })
    await renderBacktest()
    expect(await screen.findByText('回测历史读取失败')).toBeInTheDocument()
    expect(screen.getByText('回测历史响应格式无效')).toBeInTheDocument()
  })

  it('lists the runs and the fills as cards on a narrow screen', async () => {
    window.matchMedia = narrowScreens
    serveBacktest()
    await renderBacktest(`/backtest?run=${RUN}`)
    const runs = await screen.findByRole('list', { name: '回测历史' })
    expect(within(runs).getAllByRole('listitem')).toHaveLength(2)
    expect(within(runs).getByRole('button', { name: '已打开运行 ec383599' })).toBeDisabled()
    expect(within(screen.getByRole('list', { name: '成交记录' })).getAllByRole('listitem')).toHaveLength(8)
    expect(screen.queryByRole('table', { name: '成交记录' })).not.toBeInTheDocument()
  })

  it('says when no run was found', async () => {
    serveBacktest({ recent: [() => respondWith('backtests/recent.empty')] })
    await renderBacktest()
    expect(await screen.findByText('未查到回测运行；完成一次回测后会出现在这里。')).toBeInTheDocument()
  })

  it('hides the history from a refused account until a read succeeds, other failures included [D-B7-32] [D-B7-33] [D-B7-34]', async () => {
    const calls = serveBacktest({ recent: [() => refused(), () => broken(), () => recentWithTwo()] })
    const { queryClient } = await renderBacktest(`/backtest?compare=${RUN},${OTHER}`)
    expect(await screen.findByText('当前账号无权查看回测历史')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '回测历史' })).not.toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '运行对比' })).not.toBeInTheDocument()
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['execution', 'recent-runs'] })
    })
    expect(screen.getByText('当前账号无权查看回测历史')).toBeInTheDocument()
    expect(screen.queryByText('回测历史读取失败')).not.toBeInTheDocument()
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['execution', 'recent-runs'] })
    })
    expect(await history()).toBeInTheDocument()
    expect(calls.recent).toHaveLength(3)
  })

  it('shows the latest history read only, an earlier one landing later is dropped, and nothing after the page is left [D-B7-39] [D-B7-40]', async () => {
    const gate = deferred()
    const calls = serveBacktest({
      recent: [
        () => recentWithTwo(),
        async () => {
          await gate.promise
          return respondWith('backtests/recent.empty')
        },
        () => respondWith('backtests/recent.ok'),
      ],
    })
    const { queryClient, router } = await renderBacktest()
    await history()
    void queryClient.invalidateQueries({ queryKey: ['execution', 'recent-runs'] })
    await waitFor(() => {
      expect(calls.recent).toHaveLength(2)
    })
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['execution', 'recent-runs'] })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(within(await history()).getAllByRole('row')).toHaveLength(3)
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    expect(screen.queryByRole('table', { name: '回测历史' })).not.toBeInTheDocument()
  })
})
