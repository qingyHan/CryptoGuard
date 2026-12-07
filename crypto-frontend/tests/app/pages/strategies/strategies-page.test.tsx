import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { sample } from '@test/fixtures/samples'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/strategies'), import('@/shared/ui/dialog/dialog-impl')])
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

type Json = Record<string, unknown>
const isJson = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value)

/** The captured list, with `change` applied to its rows. */
function listWith(change: (rows: Json[]) => Json[] = (rows) => rows): Response {
  const { body } = sample('strategies/list.ok')
  const rows = isJson(body) && Array.isArray(body['data']) ? body['data'].filter(isJson) : []
  return HttpResponse.json({ code: 200, message: 'Success', data: change(rows) })
}

/** A fresh observation as returned by the strategy monitor. */
function evaluationWith(changes: Json = {}): Json {
  const now = Date.now()
  return {
    status: 'EVALUATED',
    observedAt: new Date(now - 1000).toISOString(),
    validUntil: new Date(now + 29_000).toISOString(),
    targetCount: 1,
    evaluatedTargetCount: 1,
    reasons: {},
    ...changes,
  }
}

const listWithEvaluation = (id: number, evaluation = evaluationWith()): Response =>
  listWith((rows) => rows.map((each) => (each['id'] === id ? { ...each, evaluation } : each)))

/** The R-06 capture (strategy 2 stored with an out-of-range threshold), with `change` applied to its rows. */
function nonCompliantWith(change: (rows: Json[]) => Json[] = (rows) => rows): Response {
  const { body } = sample('strategies/list.non-compliant')
  const rows = isJson(body) && Array.isArray(body['data']) ? body['data'].filter(isJson) : []
  return HttpResponse.json({ code: 200, message: 'Success', data: change(rows) })
}
const refused = (): Response =>
  HttpResponse.json({ code: 403, message: 'Access Denied', success: false }, { status: 403 })
const broken = (): Response =>
  HttpResponse.json({ code: 500, message: '服务器内部错误', success: false }, { status: 500 })

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

type Answer = () => Response | Promise<Response>

interface Write {
  method: string
  path: string
  search: string
  body: unknown
}

interface Serve {
  /** The list, in turn for successive reads (the last repeating). */
  lists?: Answer[]
  validate?: Answer
  save?: Answer
  update?: Answer
  toggle?: Answer
  remove?: Answer
}

/** Serves the page and records every write (validate included). */
function serveStrategies({
  lists = [() => listWith()],
  validate = () => respondWith('strategies/validate.ok'),
  save = () => respondWith('strategies/created'),
  update = () => respondWith('strategies/updated'),
  toggle = () => respondWith('strategies/toggled'),
  remove = () => respondWith('strategies/deleted'),
}: Serve = {}) {
  const writes: Write[] = []
  let reads = 0
  const record = async (request: Request): Promise<void> => {
    const url = new URL(request.url)
    const text = await request.text()
    writes.push({
      method: request.method,
      path: url.pathname,
      search: url.search,
      body: text === '' ? undefined : JSON.parse(text),
    })
  }
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/strategies', () => {
      reads += 1
      const answer = lists[Math.min(reads - 1, lists.length - 1)] ?? lists[0]
      if (answer === undefined) throw new TypeError('No answer.')
      return answer()
    }),
    http.post('/api/strategies/validate', async ({ request }) => {
      await record(request)
      return validate()
    }),
    http.post('/api/strategies', async ({ request }) => {
      await record(request)
      return save()
    }),
    http.put('/api/strategies/:id/toggle', async ({ request }) => {
      await record(request)
      return toggle()
    }),
    http.put('/api/strategies/:id', async ({ request }) => {
      await record(request)
      return update()
    }),
    http.delete('/api/strategies/:id', async ({ request }) => {
      await record(request)
      return remove()
    }),
  )
  return { writes, reads: () => reads }
}

async function renderStrategies(path = '/strategies') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '策略配置', level: 1 })
  return rendered
}

const table = (): Promise<HTMLElement> => screen.findByRole('table', { name: '策略列表' })
const row = async (name: string): Promise<HTMLElement> => {
  const found = within(await table())
    .getAllByRole('row')
    .find((each) => each.textContent.includes(name))
  if (found === undefined) throw new TypeError(`No row ${name}.`)
  return found
}

describe('strategies page · the list', () => {
  it('lists every strategy with its type, pairs and parameters in words, its state and when it last fired', async () => {
    serveStrategies()
    await renderStrategies()
    expect(within(await table()).getAllByRole('row')).toHaveLength(5)
    const bnb = await row('BNB 交易量异常检测')
    expect(bnb).toHaveTextContent('交易量异常')
    expect(bnb).toHaveTextContent('BNB-USDT')
    expect(bnb).toHaveTextContent('倍数 3 倍 · 基准窗口 24 小时')
    expect(within(bnb).getByRole('switch', { name: '启用 BNB 交易量异常检测' })).toBeChecked()
    expect(within(bnb).getByRole('link', { name: /查看 BNB-USDT 的预警/ })).toHaveAttribute(
      'href',
      '/alerts?symbol=BNB-USDT',
    )
    expect(await row('BTC 价格暴涨监控')).toHaveTextContent('从未触发')
    expect(
      screen.getByText(/共 4 条，启用 4 条 · 交易量异常 1 · 价格暴涨 1 · 价格暴跌 1 · 巨鲸交易 1/),
    ).toBeInTheDocument()
  })

  it('narrows the list by words, type and state, and keeps the conditions in the address', async () => {
    const user = userEvent.setup()
    serveStrategies({
      lists: [() => listWith((rows) => rows.map((each) => (each['id'] === 2 ? { ...each, enabled: false } : each)))],
    })
    const { router } = await renderStrategies()
    await table()
    await user.type(screen.getByRole('searchbox', { name: '搜索名称或描述' }), '暴')
    await waitFor(async () => {
      expect(within(await table()).getAllByRole('row')).toHaveLength(3)
    })
    await user.click(screen.getByRole('radio', { name: '已停用' }))
    await waitFor(async () => {
      expect(within(await table()).getAllByRole('row')).toHaveLength(2)
    })
    expect(router.state.location.search).toMatchObject({ q: '暴', state: 'disabled' })
    await user.selectOptions(screen.getByRole('combobox', { name: '类型' }), 'WHALE_TRADE')
    expect(await screen.findByText('没有符合条件的策略。')).toBeInTheDocument()
  })

  it('shows a loading state while reading, and invites creating the first strategy when there is none [D-S7-11] [D-S7-12]', async () => {
    const gate = deferred()
    serveStrategies({
      lists: [
        async () => {
          await gate.promise
          return listWith(() => [])
        },
      ],
    })
    await renderStrategies()
    expect(screen.getByText('正在读取策略').parentElement).toHaveAttribute('aria-busy', 'true')
    gate.release()
    expect(await screen.findByText('尚未配置策略，点「新建策略」开始。')).toBeInTheDocument()
  })

  it('names unreadable parameters as a failed read that can be retried, with no list [D-S7-08]', async () => {
    const user = userEvent.setup()
    serveStrategies({
      lists: [
        () => listWith((rows) => rows.map((each, index) => (index === 0 ? { ...each, parameters: '{bad' } : each))),
        () => listWith(),
      ],
    })
    await renderStrategies()
    expect(await screen.findByText('策略列表读取失败')).toBeInTheDocument()
    expect(screen.getByText('策略参数响应格式无效')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '策略列表' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(within(await table()).getAllByRole('row')).toHaveLength(5)
  })

  it('keeps the strategies already read when a refresh fails, and says so [D-S7-13→M65]', async () => {
    const user = userEvent.setup()
    serveStrategies({
      lists: [
        () => listWithEvaluation(1),
        () => broken(),
        () =>
          listWithEvaluation(
            1,
            evaluationWith({ status: 'NOT_EVALUATED', evaluatedTargetCount: 0, reasons: { MISSING_QUOTE: 1 } }),
          ),
      ],
    })
    await renderStrategies()
    const observed = within(await row('BTC 价格暴涨监控'))
    expect(observed.getByRole('button', { name: /^已判定.*判定详情/ })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '刷新策略' }))
    expect(await screen.findByText(/最近一次刷新失败（服务内部错误），显示的是之前读到的策略/)).toBeInTheDocument()
    expect(within(await table()).getAllByRole('row')).toHaveLength(5)
    expect(observed.getByText('近期判定暂无法确认')).toBeInTheDocument()
    expect(observed.queryByRole('button', { name: /判定详情/ })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    await user.click(await observed.findByRole('button', { name: /^未判定.*判定详情/ }))
    const details = within(await screen.findByRole('dialog', { name: '判定详情' }))
    expect(details.getByText('缺少报价（1 个目标）')).toBeInTheDocument()
  })

  it('shows a partial judgement on a phone, then expires it without fetching the list again', async () => {
    screenWidth(390)
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'], shouldAdvanceTime: true })
    try {
      vi.setSystemTime(new Date('2026-12-01T00:00:00Z'))
      const { reads } = serveStrategies({
        lists: [
          () =>
            listWithEvaluation(
              1,
              evaluationWith({
                status: 'PARTIALLY_EVALUATED',
                observedAt: '2026-11-30T23:59:59Z',
                validUntil: '2026-12-01T00:00:29Z',
                targetCount: 2,
                reasons: { KLINE_QUERY_FAILED: 1 },
              }),
            ),
        ],
      })
      await renderStrategies()
      const cards = within(await screen.findByRole('list', { name: '策略列表' }))
      const card = cards.getAllByRole('listitem').find((each) => each.textContent.includes('BTC 价格暴涨监控'))
      if (card === undefined) throw new TypeError('The strategy card is missing.')
      const observed = within(card)
      expect(observed.getByText('最近一轮部分判定（1/2 个目标）')).toBeInTheDocument()
      expect(observed.getByText('分钟 K 线查询失败（1 个目标）')).toBeInTheDocument()
      expect(card.querySelector('time')).toHaveAttribute('datetime', '2026-11-30T23:59:59.000Z')
      await act(async () => {
        await vi.advanceTimersByTimeAsync(29_000)
      })
      expect(observed.getByText('暂无近期判定观测')).toBeInTheDocument()
      expect(observed.queryByText(/分钟 K 线查询失败/)).not.toBeInTheDocument()
      expect(reads()).toBe(1)
    } finally {
      vi.useRealTimers()
    }
  })

  it('shows the latest read only: an earlier answer that lands later is dropped [D-S7-14] [D-S7-15]', async () => {
    const gate = deferred()
    const serve = serveStrategies({
      lists: [
        () => listWith(),
        async () => {
          await gate.promise
          return listWith((rows) => rows.slice(0, 1))
        },
        () => listWith((rows) => rows.slice(0, 2)),
      ],
    })
    const { reads } = serve
    const { queryClient } = await renderStrategies()
    await table()
    void queryClient.invalidateQueries({ queryKey: ['strategies'] })
    await waitFor(() => {
      expect(reads()).toBe(2)
    })
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['strategies'] })
    })
    await waitFor(async () => {
      expect(within(await table()).getAllByRole('row')).toHaveLength(3)
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(within(await table()).getAllByRole('row')).toHaveLength(3)
  })
})

describe('strategies page · switching', () => {
  it('switches a row at once, asks with the target state, and keeps the rest of the list on screen', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const refresh = deferred()
    const { writes } = serveStrategies({
      lists: [
        () => listWithEvaluation(2),
        async () => {
          await refresh.promise
          return listWith((rows) => rows.map((each) => (each['id'] === 2 ? { ...each, enabled: false } : each)))
        },
      ],
      toggle: async () => {
        await gate.promise
        return respondWith('strategies/toggled')
      },
    })
    const { queryClient } = await renderStrategies()
    const toggle = within(await row('ETH 价格暴跌预警')).getByRole('switch', { name: '启用 ETH 价格暴跌预警' })
    await user.click(toggle)
    expect(toggle).not.toBeChecked()
    expect(toggle).toBeDisabled()
    expect(within(await row('ETH 价格暴跌预警')).getByText('应用中…')).toBeInTheDocument()
    expect(within(await table()).getAllByRole('row')).toHaveLength(5)
    gate.release()
    try {
      await waitFor(() => {
        expect(toggle).toBeEnabled()
      })
      expect(queryClient.getQueryData(['strategies', 'list'])).toEqual(
        expect.arrayContaining([expect.objectContaining({ id: 2, enabled: false, evaluation: undefined })]),
      )
    } finally {
      refresh.release()
    }
    expect(writes).toEqual([
      { method: 'PUT', path: '/api/strategies/2/toggle', search: '?enabled=false', body: undefined },
    ])
    expect(toggle).not.toBeChecked()
  })

  it('undoes a refused switch and says why in the row [D-S7-16] [D-S7-17]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const { writes } = serveStrategies({
      lists: [() => listWithEvaluation(4)],
      toggle: async () => {
        await gate.promise
        return broken()
      },
    })
    await renderStrategies()
    const strategyName = 'SOL 巨鲸交易监控'
    const observed = async () => within(await row(strategyName))
    const toggle = (await observed()).getByRole('switch', { name: `启用 ${strategyName}` })
    expect((await observed()).getByRole('button', { name: /^已判定.*判定详情/ })).toBeInTheDocument()
    await user.click(toggle)
    try {
      const pending = await observed()
      expect(await pending.findByText('应用中…')).toBeInTheDocument()
      expect(pending.queryByRole('button', { name: /判定详情/ })).not.toBeInTheDocument()
    } finally {
      gate.release()
    }
    expect(await (await observed()).findByRole('alert')).toHaveTextContent('停用失败：服务内部错误')
    const restored = await observed()
    expect(restored.getByRole('switch', { name: `启用 ${strategyName}` })).toBeChecked()
    expect(restored.getByRole('button', { name: /^已判定.*判定详情/ })).toBeInTheDocument()
    expect(writes[0]).toMatchObject({ path: '/api/strategies/4/toggle', search: '?enabled=false' })
  })
})

describe('strategies page · creating and editing', () => {
  it('clears the saved strategy’s old observation while its updated configuration is read', async () => {
    const user = userEvent.setup()
    const refresh = deferred()
    serveStrategies({
      update: () => HttpResponse.json({ code: 200, data: { id: 1, strategyName: 'BTC 价格暴涨监控', enabled: true } }),
      lists: [
        () => listWithEvaluation(1),
        async () => {
          await refresh.promise
          return listWith()
        },
      ],
    })
    await renderStrategies()
    const observed = within(await row('BTC 价格暴涨监控'))
    expect(observed.getByRole('button', { name: /^已判定.*判定详情/ })).toBeInTheDocument()
    await user.click(observed.getByRole('button', { name: '编辑 BTC 价格暴涨监控' }))
    const drawer = await screen.findByRole('dialog', { name: '编辑策略：BTC 价格暴涨监控' })
    await user.type(within(drawer).getByRole('textbox', { name: /描述/ }), '补充说明')
    await user.click(within(drawer).getByRole('button', { name: '保存' }))
    try {
      expect(await screen.findByText('策略「BTC 价格暴涨监控」已保存')).toBeInTheDocument()
      expect(observed.getByText('暂无近期判定观测')).toBeInTheDocument()
      expect(observed.queryByRole('button', { name: /判定详情/ })).not.toBeInTheDocument()
    } finally {
      refresh.release()
    }
  })

  it('replays the draft on one of its pairs and says how often it would have fired, and that the data was short [FR-42→M100]', async () => {
    const user = userEvent.setup()
    serveStrategies()
    const bodies: unknown[] = []
    server.use(
      http.post('/api/strategies/preview', async ({ request }) => {
        bodies.push(await request.json())
        return respondWith('strategies/preview.whale')
      }),
    )
    await renderStrategies()
    await table()
    await user.click(screen.getByRole('button', { name: '新建策略' }))
    const drawer = await screen.findByRole('dialog', { name: '新建策略' })
    await user.selectOptions(within(drawer).getByRole('combobox', { name: '策略类型' }), 'WHALE_TRADE')
    await user.click(within(drawer).getByRole('switch', { name: '全部交易对' }))
    const preview = within(drawer).getByRole('region', { name: '预览命中' })
    await user.click(within(preview).getByRole('button', { name: '回放最近 24 小时' }))

    expect(await within(preview).findByText('BTC-USDT 最近 6 小时会触发 3 次')).toBeInTheDocument()
    expect(preview).toHaveTextContent('口径：1m 收盘价回放，冷却 5 分钟。')
    expect(preview).toHaveTextContent('数据不全：只回放到 17 根 1 分钟 K 线（应有 360 根）')
    expect(bodies[0]).toMatchObject({ strategyType: 'WHALE_TRADE', parameters: { minAmount: 100000 }, hours: 24 })
  })

  it('says why the backend refused a preview, in its words [FR-42→M100]', async () => {
    const user = userEvent.setup()
    serveStrategies()
    server.use(http.post('/api/strategies/preview', () => respondWith('strategies/preview.refused')))
    await renderStrategies()
    await table()
    await user.click(screen.getByRole('button', { name: '新建策略' }))
    const drawer = await screen.findByRole('dialog', { name: '新建策略' })
    await user.click(within(drawer).getByRole('switch', { name: '全部交易对' }))
    const preview = within(drawer).getByRole('region', { name: '预览命中' })
    await user.click(within(preview).getByRole('button', { name: '回放最近 24 小时' }))
    expect(await within(preview).findByRole('alert')).toHaveTextContent(/^预览失败：.*threshold 须在 0\.1 到 50 之间/)
  })

  it('checks the draft here, then with the backend, then creates it with numbers, pairs and its state', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies()
    await renderStrategies()
    await table()
    await user.click(screen.getByRole('button', { name: '新建策略' }))
    const drawer = await screen.findByRole('dialog', { name: '新建策略' })

    await user.click(within(drawer).getByRole('button', { name: '创建' }))
    expect(within(drawer).getByText('请填写策略名称')).toBeInTheDocument()
    expect(within(drawer).getByText('请选择交易对，或选「全部交易对」')).toBeInTheDocument()
    expect(writes).toEqual([])

    await user.type(within(drawer).getByRole('textbox', { name: /策略名称/ }), 'BTC 与 ETH 暴涨')
    await user.click(within(drawer).getByRole('checkbox', { name: 'BTC-USDT' }))
    await user.click(within(drawer).getByRole('checkbox', { name: 'ETH-USDT' }))
    const threshold = within(drawer).getByRole('textbox', { name: /上涨阈值/ })
    await user.clear(threshold)
    await user.type(threshold, '60')
    await user.click(within(drawer).getByRole('button', { name: '创建' }))
    expect(within(drawer).getByText('上涨阈值须在 0.1%–50%之间')).toBeInTheDocument()
    expect(writes).toEqual([])

    await user.clear(threshold)
    await user.type(threshold, '4.5')
    await user.click(within(drawer).getByRole('button', { name: '创建' }))
    expect(await screen.findByText('策略「B4 采样」已创建')).toBeInTheDocument()
    const body = {
      strategyName: 'BTC 与 ETH 暴涨',
      strategyType: 'PRICE_SPIKE',
      symbols: 'BTC-USDT,ETH-USDT',
      parameters: { threshold: 4.5, timeWindow: 60 },
      description: '',
      enabled: true,
    }
    expect(writes).toEqual([
      { method: 'POST', path: '/api/strategies/validate', search: '', body },
      { method: 'POST', path: '/api/strategies', search: '', body },
    ])
    expect(screen.queryByRole('dialog', { name: '新建策略' })).not.toBeInTheDocument()
  })

  it('shows each problem the backend’s check found, in its words, and saves nothing [FR-09→M91]', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies({ validate: () => respondWith('strategies/validate.refused') })
    await renderStrategies()
    await table()
    await user.click(screen.getByRole('button', { name: '新建策略' }))
    const drawer = await screen.findByRole('dialog', { name: '新建策略' })
    await user.type(within(drawer).getByRole('textbox', { name: /策略名称/ }), '全市场暴涨')
    await user.click(within(drawer).getByRole('switch', { name: '全部交易对' }))
    await user.click(within(drawer).getByRole('button', { name: '创建' }))
    expect(await within(drawer).findByText('后端判定配置无效')).toBeInTheDocument()
    expect(
      within(drawer).getByText('threshold 须在 0.1 到 50 之间，收到：60；交易对不在可采集范围内：DOGE-USDT', {
        exact: false,
      }),
    ).toBeInTheDocument()
    expect(writes.map((write) => write.path)).toEqual(['/api/strategies/validate'])
    expect(writes[0]?.body).toMatchObject({ symbols: '*' })
  })

  it('edits with the strategy’s own values, restores what was typed when switching types back, and keeps its state', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies({
      lists: [() => listWith((rows) => rows.map((each) => (each['id'] === 2 ? { ...each, enabled: false } : each)))],
    })
    await renderStrategies()
    await user.click(within(await row('ETH 价格暴跌预警')).getByRole('button', { name: '编辑 ETH 价格暴跌预警' }))
    const drawer = await screen.findByRole('dialog', { name: '编辑策略：ETH 价格暴跌预警' })
    const threshold = within(drawer).getByRole('textbox', { name: /下跌阈值/ })
    expect(threshold).toHaveValue('3')
    await user.clear(threshold)
    await user.type(threshold, '2.5')
    await user.selectOptions(within(drawer).getByRole('combobox', { name: '策略类型' }), 'WHALE_TRADE')
    expect(within(drawer).getByRole('textbox', { name: /最小金额/ })).toHaveValue('100000')
    await user.selectOptions(within(drawer).getByRole('combobox', { name: '策略类型' }), 'PRICE_DROP')
    expect(within(drawer).getByRole('textbox', { name: /下跌阈值/ })).toHaveValue('2.5')
    expect(within(drawer).getByRole('switch', { name: '启用' })).not.toBeChecked()
    await user.click(within(drawer).getByRole('button', { name: '保存' }))
    expect(await screen.findByText('策略「B4 采样」已保存')).toBeInTheDocument()
    expect(writes.at(-1)).toMatchObject({
      method: 'PUT',
      path: '/api/strategies/2',
      body: { symbols: 'ETH-USDT', parameters: { threshold: 2.5, timeWindow: 30 }, enabled: false },
    })
  })

  it('shows a type the engine does not run read-only, submits it as stored, and shows why the backend refuses it [FR-39→M91]', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies({
      validate: () => respondWith('strategies/validate.unsupported'),
      lists: [
        () =>
          listWith((rows) => [
            ...rows,
            {
              id: 8,
              strategyName: '旧波动率',
              strategyType: 'VOLATILITY_ALERT',
              symbols: '*',
              enabled: true,
              parameters: { window: 30 },
            },
          ]),
      ],
    })
    await renderStrategies()
    const legacy = await row('旧波动率')
    expect(legacy).toHaveTextContent('波动率预警（旧类型）')
    expect(legacy).toHaveTextContent('全部交易对')
    expect(legacy).toHaveTextContent('window 30')
    // On, it can be switched off.
    expect(within(legacy).getByRole('switch', { name: '启用 旧波动率' })).toBeEnabled()
    await user.click(within(legacy).getByRole('button', { name: '编辑 旧波动率' }))
    const drawer = await screen.findByRole('dialog', { name: '编辑策略：旧波动率' })
    expect(within(drawer).getByRole('combobox', { name: /^策略类型/ })).toBeDisabled()
    expect(
      within(drawer).getByText('这是旧版本的类型：参数不能在这里修改，保存时原样提交，由后端判断是否接受。'),
    ).toBeInTheDocument()
    await user.click(within(drawer).getByRole('button', { name: '保存' }))
    expect(
      await within(drawer).findByText('策略类型 VOLATILITY_ALERT 引擎不执行，不能保存；已有的这类策略可以停用或删除', {
        exact: false,
      }),
    ).toBeInTheDocument()
    expect(writes.map((write) => write.path)).toEqual(['/api/strategies/validate'])
    expect(writes[0]?.body).toMatchObject({
      strategyType: 'VOLATILITY_ALERT',
      symbols: '*',
      parameters: { window: 30 },
    })
  })

  it('switching on a type the engine does not run shows the backend’s refusal and switches back [FR-39→M91]', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies({
      toggle: () => respondWith('strategies/toggle.unrun'),
      lists: [
        () =>
          listWith((rows) => [
            ...rows,
            {
              id: 9,
              strategyName: '旧价格',
              strategyType: 'PRICE_ALERT',
              symbols: '*',
              enabled: false,
              parameters: { price: 1 },
            },
          ]),
      ],
    })
    await renderStrategies()
    const legacy = await row('旧价格')
    const toggle = within(legacy).getByRole('switch', { name: '启用 旧价格' })
    await user.click(toggle)
    expect(await within(legacy).findByRole('alert')).toHaveTextContent(
      '启用失败：策略类型 PRICE_ALERT 引擎不执行，不能启用',
    )
    expect(toggle).not.toBeChecked()
    expect(writes).toMatchObject([{ method: 'PUT', path: '/api/strategies/9/toggle', search: '?enabled=true' }])
  })

  it('marks a strategy whose stored parameters the engine skips, and shows why switching it on is refused [R-06→M106]', async () => {
    const user = userEvent.setup()
    let switches = 0
    const { writes } = serveStrategies({
      // Read again once switched off: the same capture with strategy 2 off
      lists: [
        () => nonCompliantWith(),
        () => nonCompliantWith((rows) => rows.map((each) => (each['id'] === 2 ? { ...each, enabled: false } : each))),
      ],
      // Switching off is answered as before; switching on is refused
      toggle: () =>
        ++switches === 1 ? respondWith('strategies/toggled') : respondWith('strategies/toggle.non-compliant'),
    })
    await renderStrategies()
    const skipped = await row('ETH 价格暴跌预警')
    const mark = within(skipped).getByText('参数不合规，未执行')
    expect(mark).toHaveAttribute('title', 'threshold 须在 0.1 到 50 之间，收到：80')
    expect(within(await row('BTC 价格暴涨监控')).queryByText(/参数不合规/)).not.toBeInTheDocument()

    const toggle = within(skipped).getByRole('switch', { name: '启用 ETH 价格暴跌预警' })
    await user.click(toggle)
    // Off: still marked, since switching it on will be refused
    await waitFor(() => {
      expect(within(skipped).getByTitle('threshold 须在 0.1 到 50 之间，收到：80')).toHaveTextContent(/^参数不合规：/)
    })
    expect(toggle).not.toBeChecked()

    await user.click(toggle)
    expect(await within(skipped).findByRole('alert')).toHaveTextContent(
      '启用失败：参数不合规，不能启用：threshold 须在 0.1 到 50 之间，收到：80',
    )
    expect(writes).toMatchObject([
      { method: 'PUT', path: '/api/strategies/2/toggle', search: '?enabled=false' },
      { method: 'PUT', path: '/api/strategies/2/toggle', search: '?enabled=true' },
    ])
  })

  it('edits an older type the engine runs as its twin, with the twin’s parameters, and keeps its type', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies({
      lists: [
        () =>
          listWith((rows) => [
            ...rows,
            {
              id: 10,
              strategyName: '旧巨鲸',
              strategyType: 'WHALE_ALERT',
              symbols: 'BTC-USDT',
              enabled: true,
              parameters: { minAmount: '200000' },
            },
          ]),
      ],
    })
    await renderStrategies()
    const legacy = await row('旧巨鲸')
    expect(legacy).toHaveTextContent('最小金额 200,000 USDT')
    await user.click(within(legacy).getByRole('button', { name: '编辑 旧巨鲸' }))
    const drawer = await screen.findByRole('dialog', { name: '编辑策略：旧巨鲸' })
    expect(within(drawer).getByRole('combobox', { name: /^策略类型/ })).toBeDisabled()
    expect(
      within(drawer).getByText('这是旧版本的类型：后端按对应的新类型执行，参数可以修改；类型不能更改。'),
    ).toBeInTheDocument()
    const amount = within(drawer).getByRole('textbox', { name: /^最小金额/ })
    expect(amount).toHaveValue('200000')
    await user.clear(amount)
    await user.type(amount, '5000')
    await user.click(within(drawer).getByRole('button', { name: '保存' }))
    expect(within(drawer).getByText(/最小金额须在/)).toBeInTheDocument()
    await user.clear(amount)
    await user.type(amount, '300000')
    await user.click(within(drawer).getByRole('button', { name: '保存' }))
    await screen.findByText(/已保存/)
    expect(writes.at(-1)?.body).toMatchObject({ strategyType: 'WHALE_ALERT', parameters: { minAmount: 300000 } })
  })
})

describe('strategies page · deleting', () => {
  it('asks first, naming the strategy, then deletes it and reads the list again', async () => {
    const user = userEvent.setup()
    const { writes, reads } = serveStrategies()
    await renderStrategies()
    await user.click(within(await row('BTC 价格暴涨监控')).getByRole('button', { name: '删除 BTC 价格暴涨监控' }))
    const confirm = await screen.findByRole('alertdialog', { name: '删除策略' })
    expect(confirm).toHaveTextContent('删除「BTC 价格暴涨监控」（价格暴涨）后，引擎不再按它监控，且无法恢复。')
    await user.click(within(confirm).getByRole('button', { name: '删除' }))
    expect(await screen.findByText('策略「BTC 价格暴涨监控」已删除')).toBeInTheDocument()
    expect(writes).toEqual([{ method: 'DELETE', path: '/api/strategies/1', search: '', body: undefined }])
    await waitFor(() => {
      expect(reads()).toBe(2)
    })
  })

  it('says a delete that did not happen, in the backend’s words', async () => {
    const user = userEvent.setup()
    serveStrategies({ remove: () => respondWith('strategies/not-found') })
    await renderStrategies()
    await user.click(within(await row('BTC 价格暴涨监控')).getByRole('button', { name: '删除 BTC 价格暴涨监控' }))
    await user.click(
      within(await screen.findByRole('alertdialog', { name: '删除策略' })).getByRole('button', { name: '删除' }),
    )
    expect(await screen.findByText(/删除「BTC 价格暴涨监控」失败：服务没有这项数据/)).toBeInTheDocument()
  })

  it('does not delete once the page is left, and says nothing of a failure that lands later [D-S7-05] [D-S7-06]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const { writes } = serveStrategies({
      remove: async () => {
        await gate.promise
        return broken()
      },
    })
    const { router } = await renderStrategies()
    await user.click(within(await row('BTC 价格暴涨监控')).getByRole('button', { name: '删除 BTC 价格暴涨监控' }))
    await user.click(
      within(await screen.findByRole('alertdialog', { name: '删除策略' })).getByRole('button', { name: '删除' }),
    )
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(screen.queryByText(/删除没有完成/)).not.toBeInTheDocument()
    expect(writes).toHaveLength(1)

    await act(async () => {
      await router.navigate({ to: '/strategies' })
    })
    await user.click(within(await row('ETH 价格暴跌预警')).getByRole('button', { name: '删除 ETH 价格暴跌预警' }))
    await screen.findByRole('alertdialog', { name: '删除策略' })
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    expect(screen.queryByRole('alertdialog', { name: '删除策略' })).not.toBeInTheDocument()
    expect(writes).toHaveLength(1)
  })

  it('shows a read that lands after the page was left when the page is opened again [D-S7-07→M65]', async () => {
    const gate = deferred()
    serveStrategies({
      lists: [
        async () => {
          await gate.promise
          return listWith((rows) => rows.slice(0, 2))
        },
        () => listWith(),
      ],
    })
    const { router } = await renderStrategies()
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    gate.release()
    await act(async () => {
      await gate.promise
    })
    await act(async () => {
      await router.navigate({ to: '/strategies' })
    })
    expect(within(await table()).getAllByRole('row').length).toBeGreaterThanOrEqual(3)
  })
})

describe('strategies page · an account that may not read it', () => {
  it('keeps an intervening read refusal when a pending switch succeeds', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const { reads } = serveStrategies({
      lists: [() => listWithEvaluation(1), () => refused(), () => broken()],
      toggle: async () => {
        await gate.promise
        return respondWith('strategies/toggled')
      },
    })
    const { queryClient } = await renderStrategies()
    await user.click(within(await row('BTC 价格暴涨监控')).getByRole('switch'))
    try {
      await act(async () => {
        await queryClient.invalidateQueries({ queryKey: ['strategies'] })
      })
      expect(await screen.findByText('当前账号无权查看策略')).toBeInTheDocument()
    } finally {
      gate.release()
    }
    await waitFor(() => expect(reads()).toBe(3))
    await waitFor(() => expect(queryClient.getQueryState(['strategies', 'list'])?.fetchStatus).toBe('idle'))
    expect(screen.getByText('当前账号无权查看策略')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '策略列表' })).not.toBeInTheDocument()
  })

  it('shows nothing, offers no create, and stays refused through other failures until a read succeeds [D-S7-01] [D-S7-02]', async () => {
    serveStrategies({ lists: [() => refused(), () => broken(), () => listWith()] })
    const { queryClient } = await renderStrategies()
    expect(await screen.findByText('当前账号无权查看策略')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '策略列表' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '新建策略' })).toBeDisabled()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()

    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['strategies'] })
    })
    expect(screen.getByText('当前账号无权查看策略')).toBeInTheDocument()
    expect(screen.queryByText('策略列表读取失败')).not.toBeInTheDocument()

    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['strategies'] })
    })
    expect(await table()).toBeInTheDocument()
  })

  it('drops an open confirmation unsent when a read is refused [D-S7-03]', async () => {
    const user = userEvent.setup()
    const { writes } = serveStrategies({ lists: [() => listWith(), () => refused()] })
    const { queryClient } = await renderStrategies()
    await user.click(within(await row('BTC 价格暴涨监控')).getByRole('button', { name: '删除 BTC 价格暴涨监控' }))
    await screen.findByRole('alertdialog', { name: '删除策略' })
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['strategies'] })
    })
    expect(await screen.findByText('当前账号无权查看策略')).toBeInTheDocument()
    expect(screen.queryByRole('alertdialog', { name: '删除策略' })).not.toBeInTheDocument()
    expect(writes).toEqual([])
  })

  it('does not bring back the list with an earlier read that lands after the refusal [D-S7-04]', async () => {
    const gate = deferred()
    const { reads } = serveStrategies({
      lists: [
        () => listWith(),
        async () => {
          await gate.promise
          return listWith()
        },
        () => refused(),
      ],
    })
    const { queryClient } = await renderStrategies()
    await table()
    void queryClient.invalidateQueries({ queryKey: ['strategies'] })
    await waitFor(() => {
      expect(reads()).toBe(2)
    })
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['strategies'] })
    })
    expect(await screen.findByText('当前账号无权查看策略')).toBeInTheDocument()
    gate.release()
    await act(async () => {
      await gate.promise
    })
    expect(screen.getByText('当前账号无权查看策略')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '策略列表' })).not.toBeInTheDocument()
  })
})
