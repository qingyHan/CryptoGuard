import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it } from 'vitest'
import 'vitest-canvas-mock'

import { sample, type SampleName } from '@test/fixtures/samples'
import { paperRecovery } from '@test/fixtures/paper-recovery'
import { respondWith, runTagsFor } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/paper-trading'), import('@/shared/ui/dialog/dialog-impl')])
}, 30_000)

const ACCOUNT = 'e404eb26a93440fda2b49766920efd92'
const FROM_BACKTEST = 'd9f9508c66234b12967fc72d0bf971b9'

type Json = Record<string, unknown>
const isJson = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value)

/** A sample's `data` with `change` applied, as the backend's answer. */
function answer(name: SampleName, change: (data: Json) => Json = (data) => data): Response {
  const { body } = sample(name)
  const data = isJson(body) && isJson(body['data']) ? body['data'] : {}
  return HttpResponse.json({ code: 200, message: 'Success', data: change(data) })
}

/** The captured account with the new recovery contract; its fills retain their market facts. */
function recoveredAccount(state: 'GAP' | 'RECOVERING' | 'CURRENT' | 'WAITING', read = false): Response {
  return HttpResponse.json(paperRecovery(state, ACCOUNT, read))
}

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

type Answer = () => Response | Promise<Response>

interface Serve {
  /** By account id; an account not listed is not found. */
  accounts?: Readonly<Record<string, Answer>>
  /** The reader's accounts. */
  list?: Answer
  realtime?: Answer
  bar?: Answer
  start?: Answer
  stop?: Answer
  remove?: Answer
}

const renamed = (row: unknown, accountId: string): unknown => (isJson(row) ? { ...row, accountId } : row)

/** The captured list with its two rows renamed to the given accounts: the first running, the second stopped. */
const listOf = (first: string, second: string) => (): Response =>
  answer('paper/accounts', (data) => {
    const records: readonly unknown[] = Array.isArray(data['records']) ? data['records'] : []
    return { ...data, records: [renamed(records[0], first), renamed(records[1], second)] }
  })

/** An account sample answered for `accountId`. */
const as =
  (name: SampleName, accountId: string): Answer =>
  () =>
    answer(name, (data) => ({ ...data, accountId }))

/** Serves the page and records every request it makes to paper trading, with the usage events. */
function servePaper({
  accounts = { [ACCOUNT]: () => answer('paper/fed.realtime') },
  list = () => answer('paper/accounts'),
  realtime = () => answer('paper/fed.ignored'),
  bar = () => answer('paper/fed.buy'),
  start = () => answer('paper/started'),
  stop = as('paper/stopped', ACCOUNT),
  remove = () => respondWith('paper/deleted'),
}: Serve = {}) {
  const calls = { requests: [] as string[], bodies: [] as unknown[], events: [] as Json[], lists: 0 }
  const note = async (request: Request): Promise<void> => {
    const url = new URL(request.url)
    calls.requests.push(`${request.method} ${url.pathname}`)
    if (request.method === 'POST') {
      const text = await request.text()
      calls.bodies.push(text === '' ? undefined : JSON.parse(text))
    }
  }
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.post('/api/cognition/kpi/event', async ({ request }) => {
      const body: unknown = await request.json()
      if (isJson(body)) calls.events.push(body)
      return HttpResponse.json({ code: 200, message: 'Success', data: null })
    }),
    http.get('/api/paper-trading/accounts', () => {
      calls.lists += 1
      return list()
    }),
    http.post('/api/paper-trading/accounts/:accountId/stop', async ({ request }) => {
      await note(request)
      return stop()
    }),
    http.delete('/api/paper-trading/accounts/:accountId', async ({ request }) => {
      await note(request)
      return remove()
    }),
    http.get('/api/backtests/runs/:runId/tags', ({ params }) => runTagsFor(String(params['runId']))),
    http.get('/api/paper-trading/accounts/:accountId', async ({ request, params }) => {
      await note(request)
      const found = accounts[String(params['accountId'])]
      return found === undefined ? respondWith('paper/missing') : found()
    }),
    http.post('/api/paper-trading/accounts/:accountId/feed/realtime', async ({ request }) => {
      await note(request)
      return realtime()
    }),
    http.post('/api/paper-trading/accounts/:accountId/bars', async ({ request }) => {
      await note(request)
      return bar()
    }),
    http.post('/api/paper-trading/accounts', async ({ request }) => {
      await note(request)
      return start()
    }),
  )
  return calls
}

async function renderPaper(path = '/paper-trading') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '模拟盘', level: 1 })
  return rendered
}

const status = (): Promise<HTMLElement> => screen.findByRole('region', { name: '实时喂数状态' })
/** A usage event's extra, which goes over the wire as JSON text. */
function extraOf(event: Json | undefined): Json {
  const extra = event?.['extra']
  if (isJson(extra)) return extra
  if (typeof extra !== 'string') return {}
  const parsed: unknown = JSON.parse(extra)
  return isJson(parsed) ? parsed : {}
}
describe('paper trading page · opening', () => {
  it('opens on no account, says how to get one and that it never trades for real [D-P7-09]', async () => {
    const calls = servePaper()
    await renderPaper()
    expect(screen.getByText(/还没有打开账户/)).toBeInTheDocument()
    // FR-18: the backend computes a strategy account's signal, so the page no longer says it does not.
    expect(
      screen.getByText(/不会发送真实交易指令。策略账户的信号由后端按账户策略在最近 K 线上计算/),
    ).toBeInTheDocument()
    expect(screen.queryByText(/不计算策略信号/)).not.toBeInTheDocument()
    expect(screen.queryByText(/正在读取账户/)).not.toBeInTheDocument()
    expect(calls.requests).toEqual([])
  })

  it('reads the account in the address — and only it, not its performance or fills [D-P7-02→M67] [D-P7-04] [D-P7-16]', async () => {
    const calls = servePaper()
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    const panel = await status()
    expect(panel).toHaveTextContent('Account e404eb26a934')
    expect(panel).toHaveTextContent('实时模式（后端自动推进）')
    expect(panel).toHaveTextContent('数据新鲜度2 分钟（喂入时）')
    expect(panel).toHaveTextContent('信号来源SYSTEM')
    expect(panel).toHaveTextContent('行情来源REALTIME_KLINE')
    expect(calls.requests).toEqual([`GET /api/paper-trading/accounts/${ACCOUNT}`])
    expect(screen.getByRole('heading', { name: '模拟盘绩效' })).toBeInTheDocument()
  })

  it('discloses the backtest an account continues, and starts a new account from it [D-P7-10] [D-P7-11]', async () => {
    const user = userEvent.setup()
    servePaper({ accounts: { [FROM_BACKTEST]: () => answer('paper/from-backtest') } })
    await renderPaper(`/paper-trading?accountId=${FROM_BACKTEST}`)
    const source = await screen.findByRole('complementary', { name: '来源回测' })
    expect(source).toHaveTextContent('来源回测 ec3835997877')
    expect(source).toHaveTextContent('数据版本 22bb18953d2149bc')
    expect(source).toHaveTextContent('仅模拟；历史回测不代表未来表现；不会发送真实交易指令。')
    expect(await within(source).findByRole('region', { name: '运行标签' })).toHaveTextContent('参数哈希')
    // FR-21：账户的交易参数随账户返回，显示在状态里；这个样本采于 FR-21 之前，没有这些字段
    expect(source).not.toHaveTextContent('没有随账户返回')
    expect(await status()).toHaveTextContent('手续费率 · 滑点 · 仓位未提供 · 未提供 · 未提供')
    await user.click(screen.getByRole('button', { name: '新建账户' }))
    const form = await screen.findByRole('dialog', { name: '新建模拟盘账户' })
    expect(within(form).getByRole('combobox', { name: '策略标签' })).toHaveValue('MACD')
    expect(within(form).getByRole('combobox', { name: '实时周期' })).toHaveValue('1m')
    expect(within(form).getByRole('textbox', { name: '初始资金（USDT）' })).toHaveValue('10000')
  })

  it('says an account that is not there, or not the account’s, plainly', async () => {
    servePaper({ accounts: {} })
    await renderPaper('/paper-trading?accountId=nope')
    expect(
      await screen.findByText('找不到账户 nope：它不存在，或不属于当前账号。可以新建一个账户。'),
    ).toBeInTheDocument()
  })

  it('shows the backend’s return on the account’s own cash, and on the equity while holding (FR-19, FR-20)', async () => {
    servePaper({
      accounts: {
        a: () => answer('paper/started', (data) => ({ ...data, accountId: 'a' })),
        [ACCOUNT]: () => answer('paper/fed.holding'),
      },
    })
    const { router } = await renderPaper('/paper-trading?accountId=a')
    await waitFor(() => {
      expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent('最终资金$50,000.00')
    })
    expect(screen.getByRole('region', { name: '收益' })).not.toHaveTextContent('总收益率未提供')
    expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent('年化收益率未提供')
    expect(screen.queryByText(/尚无 Bar/)).not.toBeInTheDocument()

    await act(async () => {
      await router.navigate({ to: '/paper-trading', search: { accountId: ACCOUNT } })
    })
    const holding = await screen.findByRole('region', { name: '当前持仓' })
    expect(holding).toHaveTextContent('持仓市值$47,893.82')
    expect(holding).toHaveTextContent('现金$2,500.00')
    expect(holding).toHaveTextContent('持仓成本（含手续费）$47,500.00')
    expect(holding).toHaveTextContent('浮动盈亏▲ +393.82 USD')
    expect(screen.queryByText(/只计现金/)).not.toBeInTheDocument()
    expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent('总收益率▲ +0.79%')
    expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent('最终资金$50,393.82')
    expect(screen.getByRole('region', { name: '交易质量' })).toHaveTextContent('胜率无平仓回合')
    expect(screen.getByRole('region', { name: '交易质量' })).toHaveTextContent('仍持有的仓位未平，不计入回合')
    expect(screen.getByRole('region', { name: '交易质量' })).not.toHaveTextContent('按末价平仓')
    expect(screen.getByRole('region', { name: '收益' })).toHaveTextContent('年化收益率未提供')
  })

  it('lists the reader’s accounts from the backend, marks the stopped one, and switches between them (FR-17)', async () => {
    const user = userEvent.setup()
    servePaper({
      list: listOf(FROM_BACKTEST, ACCOUNT),
      accounts: { [ACCOUNT]: () => answer('paper/fed.realtime'), [FROM_BACKTEST]: () => answer('paper/from-backtest') },
    })
    const { router } = await renderPaper(`/paper-trading?accountId=${FROM_BACKTEST}`)
    await screen.findByRole('complementary', { name: '来源回测' })
    const switcher = screen.getByRole('combobox', { name: '我的账户' })
    await waitFor(() => {
      expect(within(switcher).getAllByRole('option')).toHaveLength(3)
    })
    expect(within(switcher).getAllByRole('option')[1]).not.toHaveTextContent(/已停止/)
    expect(within(switcher).getAllByRole('option')[2]).toHaveTextContent(/已停止/)
    await user.selectOptions(switcher, ACCOUNT)
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ accountId: ACCOUNT })
    })
    expect(screen.queryByText(/本浏览器/)).not.toBeInTheDocument()
  })

  it('names an account in the address that is not in the list, and says when the list could not be read (FR-17)', async () => {
    const calls = servePaper({
      list: () => HttpResponse.json({ code: 500, message: 'boom', success: false }, { status: 500 }),
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await status()
    expect(await screen.findByText(/账户列表读取失败：服务内部错误/)).toBeInTheDocument()
    const switcher = screen.getByRole('combobox', { name: '我的账户' })
    expect(within(switcher).getByRole('option', { name: /不在我的账户中/ })).toBeInTheDocument()
    await userEvent.setup().click(screen.getByRole('button', { name: '重试' }))
    await waitFor(() => {
      expect(calls.lists).toBe(2)
    })
  })

  it('shows a stopped account read-only: no feed, no debug write, no stop (FR-17)', async () => {
    const calls = servePaper({ accounts: { [ACCOUNT]: as('paper/stopped', ACCOUNT) } })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    const panel = await status()
    expect(within(panel).getByText('已停止')).toBeInTheDocument()
    expect(within(panel).getByText(/账户已停止：只读，不再接受喂数/)).toBeInTheDocument()
    expect(within(panel).getByRole('button', { name: '拉取最新实时 Bar' })).toBeDisabled()
    expect(within(panel).queryByRole('button', { name: '写入调试 Bar…' })).not.toBeInTheDocument()
    expect(within(panel).queryByRole('button', { name: '停止账户…' })).not.toBeInTheDocument()
    expect(within(panel).getByRole('button', { name: '删除账户…' })).toBeEnabled()
    expect(screen.queryByText(/后端按配置自动推进/)).not.toBeInTheDocument()
    expect(calls.requests).toEqual([`GET /api/paper-trading/accounts/${ACCOUNT}`])
  })
})

describe('paper trading page · strategy signals', () => {
  it('says a strategy account’s signal is the strategy’s own, on the recent bars (FR-18)', async () => {
    servePaper({ accounts: { [ACCOUNT]: as('paper/fed.strategy', ACCOUNT) } })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    const panel = await status()
    expect(panel).toHaveTextContent('策略（按最近 K 线计算）')
    expect(panel).toHaveTextContent('BTC-USDT · MACD')
  })

  it('says when a strategy account had too few bars for a signal and held (FR-18)', async () => {
    servePaper({
      accounts: {
        [ACCOUNT]: () =>
          answer('paper/fed.strategy', (data) => ({
            ...data,
            accountId: ACCOUNT,
            signal: 'HOLD',
            signalSource: 'STRATEGY_UNAVAILABLE',
          })),
      },
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    expect(await status()).toHaveTextContent('策略信号不可用：K 线不足或没有 K 线，本 Bar 观望')
  })
})

describe('paper trading page · stopping and deleting', () => {
  it('stops an account after saying what it means, then shows it read-only and reads the list again (FR-17)', async () => {
    const user = userEvent.setup()
    const calls = servePaper()
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '停止账户…' }))
    const confirm = await screen.findByRole('alertdialog', { name: '停止账户' })
    expect(confirm).toHaveTextContent('停止后账户只读')
    await user.click(within(confirm).getByRole('button', { name: '停止账户' }))
    // Said once where the feed outcome goes, and once in the panel as the account's state.
    expect(await screen.findAllByText(/^账户已停止：只读/)).toHaveLength(2)
    const panel = await status()
    await waitFor(() => {
      expect(within(panel).getByRole('button', { name: '拉取最新实时 Bar' })).toBeDisabled()
    })
    expect(calls.requests).toContain(`POST /api/paper-trading/accounts/${ACCOUNT}/stop`)
    await waitFor(() => {
      expect(calls.lists).toBe(2)
    })
  })

  it('says why a stop failed and leaves the account as it was', async () => {
    const user = userEvent.setup()
    servePaper({ stop: () => respondWith('paper/missing') })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '停止账户…' }))
    await user.click(
      within(await screen.findByRole('alertdialog', { name: '停止账户' })).getByRole('button', { name: '停止账户' }),
    )
    expect(await screen.findByText(/^停止失败：服务没有这项数据。账户保持原样。/)).toBeInTheDocument()
    expect(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' })).toBeEnabled()
  })

  it('deletes an account after saying it cannot be undone, then leaves it and reads the list again (FR-17)', async () => {
    const user = userEvent.setup()
    const calls = servePaper()
    const { router } = await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '删除账户…' }))
    const confirm = await screen.findByRole('alertdialog', { name: '删除账户' })
    expect(confirm).toHaveTextContent('删除不能撤销')
    await user.click(within(confirm).getByRole('button', { name: '删除账户' }))
    await waitFor(() => {
      expect(router.state.location.search.accountId).toBeUndefined()
    })
    expect(await screen.findByText(/还没有打开账户/)).toBeInTheDocument()
    expect(calls.requests).toContain(`DELETE /api/paper-trading/accounts/${ACCOUNT}`)
    await waitFor(() => {
      expect(calls.lists).toBe(2)
    })
  })

  it('reads an account again when a feed is refused because it was stopped elsewhere (FR-17)', async () => {
    const user = userEvent.setup()
    let stopped = false
    const calls = servePaper({
      accounts: { [ACCOUNT]: () => (stopped ? as('paper/stopped', ACCOUNT)() : answer('paper/fed.realtime')) },
      realtime: () => {
        stopped = true
        return respondWith('paper/fed.stopped')
      },
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    expect(await screen.findByText(/^拉取实时 Bar失败：/)).toBeInTheDocument()
    expect(await screen.findByText(/^账户已停止：只读，不再接受喂数/)).toBeInTheDocument()
    expect(calls.requests.filter((each) => each === `GET /api/paper-trading/accounts/${ACCOUNT}`)).toHaveLength(2)
    expect(calls.events).toEqual([])
  })
})

describe('paper trading page · starting', () => {
  it('starts an account from the form and opens it in the address [D-P7-01] [D-P7-12]', async () => {
    const user = userEvent.setup()
    const calls = servePaper({ accounts: { [ACCOUNT]: () => answer('paper/started') } })
    const { router } = await renderPaper()
    await user.click(screen.getByRole('button', { name: '新建账户' }))
    const form = await screen.findByRole('dialog', { name: '新建模拟盘账户' })
    const cash = within(form).getByRole('textbox', { name: '初始资金（USDT）' })
    await user.clear(cash)
    await user.type(cash, '50000')
    await user.click(within(form).getByRole('button', { name: '启动模拟盘' }))
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ accountId: ACCOUNT })
    })
    expect(calls.bodies[0]).toEqual({
      symbol: 'BTC-USDT',
      strategyType: 'MANUAL',
      interval: '1m',
      initialCash: 50000,
      feeRate: 0.001,
      slippageBps: 5,
      positionSize: 0.95,
    })
    expect(await status()).toHaveTextContent('Account e404eb26a934')
  })

  it('keeps a new account when the account the address named lands later [D-P7-15]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    servePaper({
      accounts: {
        old: async () => {
          await gate.promise
          return answer('paper/from-backtest', (data) => ({ ...data, accountId: 'old' }))
        },
        [ACCOUNT]: () => answer('paper/started'),
      },
    })
    const { router } = await renderPaper('/paper-trading?accountId=old')
    await user.click(screen.getByRole('button', { name: '新建账户' }))
    await user.click(
      within(await screen.findByRole('dialog', { name: '新建模拟盘账户' })).getByRole('button', { name: '启动模拟盘' }),
    )
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ accountId: ACCOUNT })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(await status()).toHaveTextContent('Account e404eb26a934')
    expect(screen.queryByRole('complementary', { name: '来源回测' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '新建账户' })).toBeEnabled()
  })
})

describe('paper trading page · feeding', () => {
  it.each([
    ['GAP', '实时推进已受阻', '缺少下一根已收盘 K 线，未跳过缺口。'],
    ['RECOVERING', '恢复计算中', '尚未追平'],
    ['CURRENT', '上次检查已追平', '检查目标'],
    ['WAITING', '等待已收盘数据', '缺少下一根已收盘 K 线，未跳过缺口。'],
  ] as const)(
    'discloses %s recovery and never records historical computation as a live decision',
    async (state, label, detail) => {
      const calls = servePaper({ realtime: () => recoveredAccount(state) })
      await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
      const user = userEvent.setup()
      await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
      const progress = await screen.findByRole('region', { name: '实时恢复进度' })
      expect(progress).toHaveTextContent(label)
      expect(progress).toHaveTextContent('已记录 4 根离线恢复补算，收益包含离线期间的假设成交。')
      expect(progress).toHaveTextContent('实际计算于')
      expect(screen.getAllByText(/^离线恢复补算 · 计算于/).length).toBeGreaterThan(0)
      expect(calls.events).toEqual([])
      expect(progress).toHaveTextContent(detail)
      expect(within(await status()).queryByText(/后端已有同一时刻的 Bar/)).not.toBeInTheDocument()
    },
  )

  it('reports a new ordinary advance after recovery, while retaining the historical disclosure', async () => {
    const recovered = paperRecovery('CURRENT', ACCOUNT)
    const calls = servePaper({
      realtime: () =>
        HttpResponse.json({
          ...recovered,
          data: {
            ...recovered.data,
            feedProgress: { ...recovered.data.feedProgress, processedBars: 1, recoveredBars: 0 },
          },
        }),
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await userEvent.setup().click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    const progress = await screen.findByRole('region', { name: '实时恢复进度' })
    expect(progress).toHaveTextContent('上次检查已追平')
    expect(progress).toHaveTextContent('已记录 4 根离线恢复补算')
    await waitFor(() => {
      expect(calls.events).toHaveLength(1)
    })
    expect(calls.events[0]).toMatchObject({ eventType: 'paper_trading_signal', symbol: 'BTC-USDT' })
  })

  it('shows the persisted recovery on a fresh read, without a feed action', async () => {
    const calls = servePaper({ accounts: { [ACCOUNT]: () => recoveredAccount('GAP', true) } })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    const progress = await screen.findByRole('region', { name: '实时恢复进度' })
    expect(progress).toHaveTextContent('实时推进已受阻')
    expect(progress).toHaveTextContent('已记录 4 根离线恢复补算')
    expect(calls.requests.every((request) => request.startsWith('GET '))).toBe(true)
    expect(calls.events).toEqual([])
  })
  it('pulls the newest live bar with the account’s own interval, says when it moved on, and reports it [D-P7-17] [D-P7-18] [D-P7-03]', async () => {
    const user = userEvent.setup()
    const calls = servePaper({
      accounts: { [ACCOUNT]: () => answer('paper/started', (data) => ({ ...data, interval: '5m' })) },
      realtime: () => answer('paper/fed.realtime', (data) => ({ ...data, interval: '5m', dataFreshnessMs: 1200 })),
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    expect(await screen.findByText(/^已推进到 .* 的 Bar。$/)).toBeInTheDocument()
    expect(calls.requests.at(-1)).toBe(`POST /api/paper-trading/accounts/${ACCOUNT}/feed/realtime`)
    expect(calls.bodies.at(-1)).toEqual({ interval: '5m' })
    await waitFor(() => {
      expect(calls.events).toHaveLength(1)
    })
    expect(calls.events[0]).toMatchObject({ eventType: 'paper_trading_signal', symbol: 'BTC-USDT' })
    expect(extraOf(calls.events[0])).toMatchObject({
      decisionTraceId: `paper:${ACCOUNT}:BTC-USDT:5m:1792750740000:SYSTEM:HOLD`,
      dataFreshnessMs: 1200,
      dataSource: 'REALTIME_KLINE',
    })
    expect(await status()).toHaveTextContent('行情来源REALTIME_KLINE')
  })

  it('says a bar the backend did not take left the account as it was, and reports nothing (FR-22)', async () => {
    const user = userEvent.setup()
    const calls = servePaper()
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    expect(await screen.findByText('没有新 Bar：后端已有同一时刻的 Bar，账户没有变化。')).toBeInTheDocument()
    expect(calls.events).toEqual([])
    // The answer says it was not taken and is the account as it is (FR-41 keeps its feed fields): it is
    // shown as is, with no read again.
    expect(await status()).toHaveTextContent('实时模式（后端自动推进）')
    expect(await status()).toHaveTextContent('行情来源REALTIME_KLINE')
    expect(await status()).toHaveTextContent('手续费率 · 滑点 · 仓位0.10% · 5 bps · 95.00%')
    expect(calls.requests.filter((request) => request.startsWith('GET'))).toHaveLength(1)
  })

  it('says a bar earlier than the account’s newest was not taken (FR-22)', async () => {
    const user = userEvent.setup()
    servePaper({ realtime: () => answer('paper/fed.ignored', (data) => ({ ...data, rejectReason: 'STALE' })) })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    expect(await screen.findByText('这根 Bar 早于账户的最新一根，后端没有采纳，账户没有变化。')).toBeInTheDocument()
  })

  it('does not take an ignored bar for a move when the page knew the account from before its newest bar', async () => {
    const user = userEvent.setup()
    // The page read the account before any bar; another tab fed it since. The answer carries that newer
    // bar and its feed fields, but says it did not take this one (FR-22): not a move.
    const calls = servePaper({ accounts: { [ACCOUNT]: () => answer('paper/started') } })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    expect(await screen.findByText('没有新 Bar：后端已有同一时刻的 Bar，账户没有变化。')).toBeInTheDocument()
    expect(screen.queryByText(/^已推进到/)).not.toBeInTheDocument()
    expect(calls.events).toEqual([])
  })

  it('keeps the account as it was when the answer is not an account, and reports nothing [D-P7-19]', async () => {
    const user = userEvent.setup()
    const calls = servePaper({
      realtime: () => HttpResponse.json({ code: 200, message: 'Success', data: { result: {} } }),
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    expect(await screen.findByText('拉取实时 Bar失败：返回的数据无法识别。账户保持原样。')).toBeInTheDocument()
    expect(await status()).toHaveTextContent('行情来源REALTIME_KLINE')
    expect(calls.events).toEqual([])
  })

  it('asks before writing a debug bar to an account fed automatically, then writes the signal chosen at the time [D-P7-13] [D-P7-14] [D-P7-08]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = servePaper({
      bar: async () => {
        await gate.promise
        return answer('paper/fed.buy')
      },
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '写入调试 Bar…' }))
    const confirm = await screen.findByRole('alertdialog', { name: '切换到调试写入' })
    expect(confirm).toHaveTextContent('写入调试 Bar 会让该账户退出自动喂数')
    await user.click(within(confirm).getByRole('button', { name: '继续写入调试 Bar' }))
    const debug = await screen.findByRole('region', { name: '调试写入' })
    // No fill yet: the prices are left to be typed, never a made-up default.
    const open = within(debug).getByRole('textbox', { name: '开盘价' })
    const close = within(debug).getByRole('textbox', { name: '收盘价' })
    expect(open).toHaveValue('')
    expect(within(debug).getByRole('button', { name: '写入 Bar' })).toBeDisabled()
    await user.type(open, '100')
    await user.type(close, '100')
    await user.click(within(debug).getByRole('radio', { name: '买入' }))
    await user.click(within(debug).getByRole('button', { name: '写入 Bar' }))
    // A change after the write was sent does not change what is reported.
    await user.click(within(debug).getByRole('radio', { name: '卖出' }))
    gate.release()
    expect(await screen.findByText(/^已推进到/)).toBeInTheDocument()
    expect(calls.bodies.at(-1)).toMatchObject({
      signal: 'BUY',
      feedMode: 'MANUAL_DEBUG',
      signalSource: 'MANUAL',
      open: 100,
      close: 100,
    })
    await waitFor(() => {
      expect(calls.events).toHaveLength(1)
    })
    expect(String(extraOf(calls.events[0])['decisionTraceId'])).toMatch(
      new RegExp(`^paper:${ACCOUNT}:BTC-USDT:1m:\\d+:MANUAL:BUY$`),
    )
    expect(extraOf(calls.events[0])).toMatchObject({
      signal: 'BUY',
      resultTotalReturnPct: 0,
      resultFinalCapital: 50000,
    })
  })

  it('never runs two writes at once [D-P7-07]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = servePaper({
      accounts: { [ACCOUNT]: () => answer('paper/fed.buy') },
      realtime: async () => {
        await gate.promise
        return answer('paper/fed.holding')
      },
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    const panel = await status()
    await user.click(within(panel).getByRole('button', { name: '拉取最新实时 Bar' }))
    await waitFor(() => {
      expect(within(panel).getByRole('button', { name: '拉取最新实时 Bar' })).toBeDisabled()
    })
    expect(within(panel).getByRole('button', { name: '写入调试 Bar…' })).toBeDisabled()
    expect(screen.getByRole('button', { name: '新建账户' })).toBeDisabled()
    gate.release()
    await waitFor(() => {
      expect(within(panel).getByRole('button', { name: '拉取最新实时 Bar' })).toBeEnabled()
    })
    expect(calls.requests.filter((request) => request.startsWith('POST'))).toHaveLength(1)
  })

  it('starts a debug bar at the latest fill’s price', async () => {
    const user = userEvent.setup()
    servePaper({ accounts: { [ACCOUNT]: () => answer('paper/fed.holding') } })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '写入调试 Bar…' }))
    const debug = await screen.findByRole('region', { name: '调试写入' })
    expect(within(debug).getByRole('textbox', { name: '开盘价' })).toHaveValue('102.051')
    expect(within(debug).getByRole('textbox', { name: '收盘价' })).toHaveValue('102.051')
  })

  it('dates an account whose refresh failed, and hides one that was refused until a read succeeds', async () => {
    const user = userEvent.setup()
    const answers = [
      () => answer('paper/fed.realtime'),
      () => HttpResponse.json({ code: 500, message: '服务器内部错误', success: false }, { status: 500 }),
      () => HttpResponse.json({ code: 403, message: 'Access Denied', success: false }, { status: 403 }),
      () => HttpResponse.json({ code: 502, message: 'Bad Gateway', success: false }, { status: 502 }),
      () => answer('paper/fed.realtime'),
    ]
    let reads = 0
    servePaper({
      accounts: {
        [ACCOUNT]: () => {
          const next = answers[Math.min(reads, answers.length - 1)] ?? answers[0]
          reads += 1
          return next === undefined ? answer('paper/fed.realtime') : next()
        },
      },
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await status()
    await user.click(screen.getByRole('button', { name: '刷新（只读）' }))
    expect(await screen.findByText(/最近一次读取失败，显示的是 .*读到的账户/)).toBeInTheDocument()
    expect(screen.getByRole('region', { name: '实时喂数状态' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '刷新（只读）' }))
    expect(await screen.findByText('当前账号无权查看该账户，喂数与刷新都不可用。')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '实时喂数状态' })).not.toBeInTheDocument()
    // A gateway failure says nothing about the account: still refused.
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(reads).toBe(4)
    })
    expect(screen.getByText('当前账号无权查看该账户，喂数与刷新都不可用。')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await status()).toBeInTheDocument()
  })

  it('says an account that could not be read as such, with a retry', async () => {
    servePaper({
      accounts: {
        [ACCOUNT]: () => HttpResponse.json({ code: 500, message: '服务器内部错误', success: false }, { status: 500 }),
      },
    })
    await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    expect(await screen.findByText('账户读取失败')).toBeInTheDocument()
    expect(screen.queryByText('来源模拟盘账户读取失败')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: /重试/ })).toBeInTheDocument()
  })

  it('drops the late answer of a feed for an account no longer shown [D-P7-06]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    servePaper({
      accounts: { [ACCOUNT]: () => answer('paper/fed.realtime'), [FROM_BACKTEST]: () => answer('paper/from-backtest') },
      realtime: async () => {
        await gate.promise
        return HttpResponse.json({ code: 500, message: '服务器内部错误', success: false }, { status: 500 })
      },
    })
    const { router } = await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    await act(async () => {
      await router.navigate({ to: '/paper-trading', search: { accountId: FROM_BACKTEST } })
    })
    await screen.findByRole('complementary', { name: '来源回测' })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(screen.queryByText(/拉取实时 Bar失败/)).not.toBeInTheDocument()
    expect(await status()).toHaveTextContent('Account d9f9508c6623')
  })

  it('applies and reports nothing once the page is left [D-P7-20]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = servePaper({
      accounts: { [ACCOUNT]: () => answer('paper/started') },
      realtime: async () => {
        await gate.promise
        return answer('paper/fed.realtime')
      },
    })
    const { router, queryClient } = await renderPaper(`/paper-trading?accountId=${ACCOUNT}`)
    await user.click(within(await status()).getByRole('button', { name: '拉取最新实时 Bar' }))
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(calls.events).toEqual([])
    const cached: unknown = queryClient.getQueryData(['execution', 'paper', ACCOUNT])
    expect(isJson(cached) ? cached['lastBarAt'] : 'none').toBeUndefined()
  })
})
