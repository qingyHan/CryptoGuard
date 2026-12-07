import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it } from 'vitest'

import { alertQueries } from '@/domains/alerts'
import { sample, type SampleName } from '@test/fixtures/samples'
import { totalPageBody } from '@test/fixtures/alert-totals'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { fakeRealtime } from '@test/realtime'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/pages/alerts'),
    import('@/pages/copilot'),
    import('@/shared/ui/dialog/dialog-impl'),
  ])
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
afterEach(() => {
  window.matchMedia = narrowScreens
})

type Json = Record<string, unknown>

const isJson = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value)

/** The object at `path` inside a sample's JSON; a sample without it is a broken test. */
function objectAt(value: unknown, ...path: string[]): Json {
  const found = path.reduce<unknown>((current, key) => (isJson(current) ? current[key] : undefined), value)
  if (!isJson(found)) throw new TypeError(`No object at ${path.join('.')}.`)
  return found
}

/** The backend's answer: a sample's `data` with `change` applied. */
const answerWith = (name: SampleName, change: (data: Json) => unknown): Response =>
  HttpResponse.json({ code: 200, message: 'Success', data: change(objectAt(sample(name).body, 'data')) })

/** The first delivery an overview lists. */
const firstDelivery = (overview: Json): Json => {
  const deliveries = overview['deliveries']
  return objectAt(Array.isArray(deliveries) ? deliveries[0] : undefined)
}

type Answer = SampleName | ((request: Request) => Response | Promise<Response>)

interface Serve {
  /** The page of alerts, in turn for successive reads (the last repeating). */
  pages?: Answer[]
  roles?: string[]
}

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

/** Serves the workspace and records every read of the list (its search) and every write. */
function serveAlerts({ pages = ['alerts/page.open'], roles = ['ROLE_USER'] }: Serve = {}) {
  const calls = { lists: [] as URLSearchParams[], totals: 0, writes: [] as string[], details: 0, overviews: 0 }
  server.use(
    http.post('/api/auth/refresh', () =>
      respondWith(roles.includes('ROLE_OPS') ? 'auth/refresh.ops' : 'auth/refresh.ok'),
    ),
    http.get('/api/auth/me', () => answerWith('auth/me.ok', (me) => ({ ...me, roles }))),
    http.get('/api/alerts', ({ request }) => {
      const search = new URL(request.url).searchParams
      if (search.get('size') === '1') {
        calls.totals += 1
        return HttpResponse.json(totalPageBody(search))
      }
      calls.lists.push(search)
      const answer = pages[Math.min(calls.lists.length - 1, pages.length - 1)] ?? 'alerts/page.open'
      return typeof answer === 'function' ? answer(request) : respondWith(answer)
    }),
    http.get('/api/alerts/:id', ({ params }) => {
      calls.details += 1
      return respondWith(params['id'] === '15' ? 'alerts/detail.with-brief' : 'alerts/detail.whale')
    }),
    http.get('/api/alerts/notifications/overview', () => {
      calls.overviews += 1
      return respondWith('alerts/notifications.overview')
    }),
    http.get('/api/alerts/notifications/rules', () => respondWith('alerts/notifications.rules.empty')),
  )
  return calls
}

async function renderAlerts(path = '/alerts') {
  const realtime = fakeRealtime()
  const rendered = await renderRoute({ history: [path], platform: { realtime: realtime.open } })
  // A detail named in the address opens the dock at once; on a narrow screen it is modal and hides the page.
  await screen.findByRole('heading', { name: '预警管理', level: 1, hidden: true })
  return { ...rendered, realtime }
}

const list = (): HTMLElement => screen.getByRole('list', { name: '预警列表' })

describe('alerts workspace · the list', () => {
  it('opens on the open alerts, newest first, 20 a page, and reads nothing of the routing tab yet [C-A7-11→M56]', async () => {
    const calls = serveAlerts()
    await renderAlerts()

    expect(await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')).toHaveLength(
      3,
    )
    expect(Object.fromEntries(calls.lists[0] ?? [])).toEqual({
      current: '1',
      size: '20',
      lifecycleStatus: 'OPEN',
      orderBy: 'trigger_time',
      orderDirection: 'desc',
    })
    expect(calls.overviews).toBe(0)
  })

  it('counts each lifecycle state under the same conditions, not the alerts on this page [C-A7-13→M56] [C-A7-38→M56]', async () => {
    serveAlerts()
    await renderAlerts()

    const states = await screen.findByRole('navigation', { name: '按状态查看' })
    expect(await within(states).findByRole('button', { name: /^待处理\s*9$/ })).toHaveAttribute('aria-current', 'true')
    expect(within(states).getByRole('button', { name: /^已确认\s*14$/ })).toBeInTheDocument()
    expect(within(states).getByRole('button', { name: /^已解除\s*14$/ })).toBeInTheDocument()
    expect(screen.queryByText(/本页/)).not.toBeInTheDocument()
  })

  it('applies a condition as soon as it is chosen, writes it to the address and pages with it [C-A7-01→M56] [C-A7-02] [C-A7-40]', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts({
      pages: [() => answerWith('alerts/page.open', (page) => ({ ...page, total: 45, pages: 3 }))],
    })
    const { router } = await renderAlerts()
    await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.selectOptions(screen.getByRole('combobox', { name: '严重度' }), '严重')
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ severity: 'critical' })
    })
    expect(calls.lists.at(-1)?.get('severity')).toBe('CRITICAL')

    await user.click(await screen.findByRole('button', { name: '下一页' }))
    await waitFor(() => {
      expect(calls.lists.at(-1)?.get('current')).toBe('2')
    })
    expect(calls.lists.at(-1)?.get('severity')).toBe('CRITICAL')
    expect(
      within(screen.getByRole('list', { name: '已生效的筛选条件' })).getByRole('button', {
        name: '清除条件：严重度 严重',
      }),
    ).toBeInTheDocument()
  })

  it('goes back to page 1 when the page size changes, and clearing one condition keeps the others [C-A7-03] [C-A7-04→M56]', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts()
    const { router } = await renderAlerts('/alerts?page=3&severity=high&read=unread')
    await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.selectOptions(screen.getByRole('combobox', { name: '每页' }), '50 条')
    await waitFor(() => {
      expect(calls.lists.at(-1)?.get('size')).toBe('50')
    })
    expect(calls.lists.at(-1)?.get('current')).toBe('1')

    await user.click(screen.getByRole('button', { name: '清除条件：严重度 高' }))
    await waitFor(() => {
      expect(router.state.location.search).not.toHaveProperty('severity', 'high')
    })
    expect(calls.lists.at(-1)?.get('severity')).toBeNull()
    expect(calls.lists.at(-1)?.get('isRead')).toBe('false')
  })

  it('a new query shows none of the old rows or choices, and a late answer to the old one changes nothing [C-A7-05] [C-A7-06]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    serveAlerts({
      pages: [
        'alerts/page.open',
        async () => {
          await gate.promise
          return respondWith('alerts/page.open')
        },
        () => HttpResponse.json(emptyPage()),
      ],
    })
    await renderAlerts()
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')
    await user.click(within(rows[0] ?? document.body).getByRole('checkbox'))
    expect(screen.getByText('已选 1 条：')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: /^已确认/ }))
    expect(await screen.findByText('读取中…')).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: '预警列表' })).not.toBeInTheDocument()
    expect(screen.queryByText(/已选/)).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: /^已解除/ }))
    expect(await screen.findByText('没有已解除的预警')).toBeInTheDocument()
    gate.release()
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })
    expect(screen.getByText('没有已解除的预警')).toBeInTheDocument()
  })

  it('stops at unmount: a read still in flight is cancelled and nothing reaches the cache [C-A7-07]', async () => {
    const gate = deferred()
    serveAlerts({
      pages: [
        async () => {
          await gate.promise
          return respondWith('alerts/page.open')
        },
      ],
    })
    const { unmount, queryClient } = await renderAlerts()
    await screen.findByText('读取中…')

    unmount()
    gate.release()
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })

    const page = queryClient.getQueryCache().findAll({ queryKey: ['alerts', 'workspace', 'records'] })
    expect(page.every((query) => query.state.data === undefined)).toBe(true)
  })

  it('says a page it cannot read is an error, not an empty list, and reads again on retry [C-A7-15] [C-A7-19]', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts({
      pages: [
        () => HttpResponse.json({ code: 200, message: 'Success', data: { total: 3, records: 'none' } }),
        'alerts/page.open',
      ],
    })
    await renderAlerts()

    const failure = await screen.findByRole('alert')
    expect(failure).toHaveTextContent('预警读取失败')
    expect(screen.queryByText(/没有待处理的预警/)).not.toBeInTheDocument()
    await user.click(within(failure).getByRole('button', { name: '重试' }))

    expect(await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')).toHaveLength(
      3,
    )
    expect(calls.lists).toHaveLength(2)
  })

  it('drops the list and the choices when the account may not read alerts [C-A7-10]', async () => {
    serveAlerts({ pages: [() => HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 })] })
    await renderAlerts()

    expect(await screen.findByText('当前账号无权查看预警。')).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: '预警列表' })).not.toBeInTheDocument()
  })

  it('keeps a refused list hidden through a later failure of another kind, until a read succeeds', async () => {
    serveAlerts({
      pages: [
        'alerts/page.open',
        () => HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 }),
        () => HttpResponse.json({ code: 502, message: 'Bad Gateway' }, { status: 502 }),
        'alerts/page.open',
      ],
    })
    const { queryClient } = await renderAlerts()
    expect(await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')).toHaveLength(
      3,
    )
    const reread = async (): Promise<void> => {
      await act(async () => {
        await queryClient.invalidateQueries({ queryKey: alertQueries.workspace() })
      })
    }
    await reread()
    expect(await screen.findByText('当前账号无权查看预警。')).toBeInTheDocument()
    // A gateway failure says nothing about the account: the list read before the refusal stays hidden.
    await reread()
    await waitFor(() => {
      expect(screen.getByText('当前账号无权查看预警。')).toBeInTheDocument()
    })
    expect(screen.queryByRole('list', { name: '预警列表' })).not.toBeInTheDocument()
    await reread()
    expect(await screen.findByRole('list', { name: '预警列表' })).toBeInTheDocument()
  })

  it('past the last page, says the alerts are on earlier pages and goes back, not that there are none', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts({
      pages: [() => answerWith('alerts/page.open', (data) => ({ ...data, records: [], total: 3 })), 'alerts/page.open'],
    })
    const { router } = await renderAlerts('/alerts?page=5')
    expect(await screen.findByText('本页已无记录')).toBeInTheDocument()
    expect(screen.queryByText(/没有.*的预警/)).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '返回第 1 页' }))
    await waitFor(() => {
      expect(calls.lists.at(-1)?.get('current')).toBe('1')
    })
    // Page 1 is the default and is left out of the address.
    expect(router.state.location.search).not.toHaveProperty('page')
  })

  it('shows the table on wide screens, the unread rows marked in words', async () => {
    screenWidth(1440)
    serveAlerts()
    await renderAlerts()

    const table = await screen.findByRole('table', { name: '预警列表' })
    const rows = await within(table).findAllByRole('row')
    expect(rows).toHaveLength(4)
    expect(rows[1]).toHaveTextContent('严重SOL-USDT巨鲸交易未读：[SOL 巨鲸交易监控]')
    expect(rows[1]).toHaveTextContent('×40')
    expect(rows[2]).toHaveTextContent('742.14')
  })
})

const emptyPage = () => ({
  code: 200,
  message: 'Success',
  data: { current: 1, size: 20, total: 0, pages: 0, records: [] },
})

describe('alerts workspace · actions', () => {
  it('acknowledges a row by its record id, says so, and reads the list again', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts()
    server.use(
      http.put('/api/alerts/:id/read', ({ params }) => {
        calls.writes.push(`read ${String(params['id'])}`)
        return HttpResponse.json({ code: 200, data: null })
      }),
    )
    await renderAlerts()
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.click(within(rows[0] ?? document.body).getByRole('button', { name: '确认' }))

    expect(await screen.findByText('已确认，并计为已读')).toBeInTheDocument()
    expect(calls.writes).toEqual(['read 4'])
    await waitFor(() => {
      expect(calls.lists.length).toBeGreaterThan(1)
    })
  })

  it('reports a batch by the backend’s real count, warning when some were not handled [C-A7-08] [C-A7-39→M56]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    let body: unknown
    server.use(
      http.put('/api/alerts/batch-read', async ({ request }) => {
        body = await request.json()
        return HttpResponse.json({ code: 200, data: { total: 2, success: 1 } })
      }),
    )
    await renderAlerts()
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')
    await user.click(within(rows[0] ?? document.body).getByRole('checkbox'))
    await user.click(within(rows[1] ?? document.body).getByRole('checkbox'))

    const batch = screen.getByText('已选 2 条：').parentElement ?? document.body
    expect(
      within(batch)
        .getAllByRole('button')
        .map((button) => button.textContent),
    ).toEqual(['确认', '解除', '删除'])
    await user.click(within(batch).getByRole('button', { name: '确认' }))

    expect(await screen.findByText('确认 1/2 条预警，部分记录未处理，请刷新确认')).toBeInTheDocument()
    expect(body).toEqual([4, 12])
  })

  it('asks before deleting from the detail, and deletes by record id', async () => {
    const user = userEvent.setup()
    serveAlerts()
    const removed: string[] = []
    server.use(
      http.delete('/api/alerts/:id', ({ params }) => {
        removed.push(String(params['id']))
        return HttpResponse.json({ code: 200, data: null })
      }),
    )
    await renderAlerts()
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.click(within(rows[0] ?? document.body).getByRole('button', { name: '详情' }))
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    await user.click(await within(dock).findByRole('button', { name: '删除' }))
    const confirm = await screen.findByRole('alertdialog', { name: '删除预警' })
    expect(confirm).toHaveTextContent('删除选中的 1 条预警，不可恢复。')
    await user.click(within(confirm).getByRole('button', { name: '删除' }))

    expect(await screen.findByText('预警已删除')).toBeInTheDocument()
    expect(removed).toEqual(['4'])
  })

  it('offers purging expired alerts only to ADMIN and OPS, saying what it really deletes and asking for the word [C-A7-09]', async () => {
    const user = userEvent.setup()
    serveAlerts({ roles: ['ROLE_USER'] })
    const first = await renderAlerts()
    await screen.findByRole('list', { name: '预警列表' })
    expect(screen.queryByRole('button', { name: '清理过期预警' })).not.toBeInTheDocument()
    first.unmount()

    serveAlerts({ roles: ['ROLE_USER', 'ROLE_OPS'] })
    let purged = 0
    server.use(
      http.delete('/api/alerts/expired', ({ request }) => {
        purged += 1
        expect(new URL(request.url).searchParams.get('days')).toBe('30')
        return HttpResponse.json({ code: 200, data: { deleted: 7, keepDays: 30 } })
      }),
    )
    await renderAlerts()
    await user.click(await screen.findByRole('button', { name: '清理过期预警' }))
    const confirm = await screen.findByRole('alertdialog', { name: '清理过期预警' })
    expect(confirm).toHaveTextContent('删除创建时间早于 30 天的全部预警记录（包括未读与待处理），不可恢复。')
    const go = within(confirm).getByRole('button', { name: '清理' })
    expect(go).toBeDisabled()
    await user.type(within(confirm).getByRole('textbox', { name: /请输入「清理」/ }), '清理')
    await user.click(go)

    expect(await screen.findByText('已清理 7 条过期预警')).toBeInTheDocument()
    expect(purged).toBe(1)
  })

  it('hands an alert to the investigation as an ALERT subject with its question in the composer, sending nothing [C-A7-41]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    let streamed = 0
    server.use(
      http.post('/api/cognition/chat/stream', () => {
        streamed += 1
        return new HttpResponse(null, { status: 503 })
      }),
    )
    await renderAlerts()
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.click(within(rows[0] ?? document.body).getByRole('button', { name: '详情' }))
    const detail = await screen.findByRole('dialog', { name: '证据坞' })
    await user.click(await within(detail).findByRole('button', { name: '让研判解释' }))

    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    expect(within(dock).getByRole('button', { name: '研判', pressed: true })).toBeInTheDocument()
    expect(await within(dock).findByRole('textbox', { name: '研判问题' })).toHaveValue(
      '我想对预警 [WHALE_TRADE] (SOL-USDT) 进行深入诊断。触发价格是 106.16，异常涨跌幅是 0%。请先查询项目内证据，再给出只读判断和后续验证建议。',
    )
    expect(within(dock).getByText('来自预警列表 · SOL-USDT')).toBeInTheDocument()
    expect(within(dock).getByText('预警 alert-1792480646268-22514184')).toBeInTheDocument()
    expect(streamed).toBe(0)
  })
})

describe('alerts workspace · realtime', () => {
  it('announces new alerts without inserting them, and reads page 1 again on request [A-R7-05] [A-R7-10] [A-R7-14→M56]', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts()
    const { realtime } = await renderAlerts('/alerts?page=2')
    await screen.findByRole('list', { name: '预警列表' })
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/tenant/1/alerts')
    })
    expect(realtime.subscribed()).toEqual(
      // Every scope of both topics, for the signed-in tenant and user (the sample's tenant 1, user 7).
      expect.arrayContaining([
        '/topic/alerts',
        '/topic/tenant/1/alerts',
        '/topic/tenant/1/user/7/alerts',
        '/topic/alert-brief',
        '/topic/tenant/1/alert-brief',
        '/topic/tenant/1/user/7/alert-brief',
      ]),
    )

    act(() => {
      realtime.deliver('/topic/tenant/1/alerts', { id: 99, alertId: 'alert-new-1' })
      realtime.deliver('/topic/tenant/1/alerts', { id: 99, alertId: 'alert-new-1' })
      realtime.deliver('/topic/tenant/1/user/7/alerts', { id: 100, alertId: 'alert-new-2' })
    })
    const bar = await screen.findByText(/有 2 条新预警/)
    expect(within(list()).getAllByRole('listitem')).toHaveLength(3)
    const before = calls.lists.length

    await user.click(within(bar).getByRole('button', { name: '刷新' }))

    await waitFor(() => {
      expect(calls.lists.length).toBeGreaterThan(before)
    })
    expect(calls.lists.at(-1)?.get('current')).toBe('1')
    expect(screen.queryByText(/条新预警/)).not.toBeInTheDocument()
  })

  it('merges a pushed brief into the alert it names, by business id or record id [C-A7-14] [A-R7-05]', async () => {
    serveAlerts()
    const { realtime } = await renderAlerts('/alerts?alert=4')
    const detail = await screen.findByRole('article', { name: '预警 alert-1792480646268-22514184' })
    expect(within(detail).queryByRole('region', { name: '自动简报' })).not.toBeInTheDocument()
    act(() => {
      realtime.connect()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/tenant/1/alert-brief')
    })

    act(() => {
      realtime.deliver('/topic/tenant/1/alert-brief', {
        alertId: 'alert-1792480646268-22514184',
        summary: '推送来的简报',
        grounded: true,
        evidenceRefs: [],
        isAdvisoryOnly: true,
      })
    })

    expect(await within(detail).findByText('推送来的简报')).toBeInTheDocument()
  })
})

describe('alerts workspace · the detail in the dock', () => {
  it('opens from the row, reads the full record and says where the data comes from [C-A7-33] [C-A7-34]', async () => {
    const user = userEvent.setup()
    const calls = serveAlerts()
    const { router } = await renderAlerts()
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.click(within(rows[1] ?? document.body).getByRole('button', { name: /RSI超买/ }))

    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ alert: '12' })
    })
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    expect(within(dock).getByRole('button', { name: '预警详情', pressed: true })).toBeInTheDocument()
    const detail = await within(dock).findByRole('article')
    expect(calls.details).toBeGreaterThan(0)
    expect(detail).toHaveTextContent('数据质量分未提供')
    expect(detail).not.toHaveTextContent('$0.00')
  })

  it('discloses a composite source, and shows the brief with its rates and evidence [C-A7-33] [C-A7-35] [C-A7-36]', async () => {
    serveAlerts()
    await renderAlerts('/alerts?alert=15')

    const detail = await screen.findByRole('article', { name: '预警 alert-1792491908099-27847aba' })
    expect(detail).toHaveTextContent('数据来源跨交易所复合市场')
    expect(within(detail).getByText(/不代表单一交易所可执行报价/)).toBeInTheDocument()
    const brief = within(detail).getByRole('region', { name: '自动简报' })
    expect(brief).toHaveTextContent('历史命中率61.0%')
    expect(brief).toHaveTextContent('30 分钟方向对齐收益0.80%')
    expect(brief).toHaveTextContent('跨模型与特征版本；收益未扣执行成本')
    expect(brief).toHaveTextContent('只读建议')
    expect(brief).toHaveTextContent('query_kline · canonical-kline')
    expect(brief).toHaveTextContent('OBSERVED')
    expect(brief).toHaveTextContent('来源标记已规范化：MODELLED → UNKNOWN')
    expect(within(detail).getByRole('region', { name: 'AI 归因分析' }).querySelector('strong')).toHaveTextContent(
      '价格驱动',
    )
  })

  it.each([
    { status: 'UNAVAILABLE', text: '简报生成时，历史统计读取失败或数据不合格。' },
    { status: 'EMPTY', text: '简报生成时，尚无同方向已回标样本。' },
    { status: 'NOT_APPLICABLE', text: '未识别到方向信号，不计算历史命中率。' },
    { status: 'UNRECOGNIZED', text: '这份简报未提供有效的历史统计资格。' },
  ])('keeps event evidence and $status historical statistics separate [C-A7-37]', async ({ status, text }) => {
    serveAlerts()
    server.use(
      http.get('/api/alerts/15', () =>
        answerWith('alerts/detail.with-brief', (record) => ({
          ...record,
          metadata: {
            ...objectAt(record, 'metadata'),
            brief: {
              ...objectAt(record, 'metadata', 'brief'),
              grounded: false,
              dataMissingReason: 'project_evidence_unavailable',
              evidenceRefs: [{ nodeId: 'n-1', toolName: 'mock', provenance: 'SYNTHETIC' }],
              historicalHitRate: null,
              historicalHitRateStatus: status,
            },
          },
        })),
      ),
    )
    await renderAlerts('/alerts?alert=15')

    const brief = await screen.findByRole('region', { name: '自动简报' })
    expect(brief).toHaveTextContent('项目证据不可用：工具取证失败')
    expect(brief).toHaveTextContent('审计锚点')
    expect(brief).toHaveTextContent('合成证据，仅作降级参考')
    expect(brief).not.toHaveTextContent('0.0%')
    expect(brief).toHaveTextContent(text)
  })

  it('closes the detail from the detail itself, so the address forgets the alert; collapsing the dock only hides it', async () => {
    const user = userEvent.setup()
    serveAlerts()
    const { router } = await renderAlerts('/alerts?alert=4')
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    const close = await within(dock).findByRole('button', { name: '关闭详情' })

    // Collapsing the dock and opening it again shows the very same detail: it was hidden, not remounted.
    await user.click(within(dock).getByRole('button', { name: '收起证据坞' }))
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '证据坞' })).not.toBeInTheDocument()
    })
    expect(router.state.location.search).toHaveProperty('alert', '4')
    await user.click(screen.getByRole('button', { name: '打开证据坞' }))
    const reopened = await screen.findByRole('dialog', { name: '证据坞' })
    expect(within(reopened).getByRole('button', { name: '关闭详情' })).toBe(close)

    await user.click(close)

    await waitFor(() => {
      expect(router.state.location.search).not.toHaveProperty('alert', '4')
    })
  })
})

describe('alerts workspace · notification routing', () => {
  it('reads the overview only when its tab opens, with 20 deliveries, and shows a first read as reading [C-A7-12] [C-A7-32]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    let limit: string | null = null
    serveAlerts()
    server.use(
      http.get('/api/alerts/notifications/overview', async ({ request }) => {
        limit = new URL(request.url).searchParams.get('limit')
        await gate.promise
        return respondWith('alerts/notifications.overview')
      }),
    )
    await renderAlerts()

    await user.click(screen.getByRole('tab', { name: '通知路由' }))

    const overview = await screen.findByRole('region', { name: /投递概况/ })
    expect(overview).toHaveAttribute('aria-busy', 'true')
    expect(within(overview).queryByText('最近投递成功')).not.toBeInTheDocument()
    await waitFor(() => expect(limit).toBe('20'))
    gate.release()
    expect(await within(overview).findByText('最近投递成功')).toBeInTheDocument()
    expect(overview).toHaveTextContent('暂无投递')
    expect(overview).toHaveTextContent('站内通知 · 就绪')
    expect(overview).toHaveTextContent('22:00–07:00，生效中')
  })

  it('a first failure is an error whose retry only reads again; after a success a failure keeps a snapshot [C-A7-20] [C-A7-21] [C-A7-22] [C-A7-29] [C-A7-30]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    let reads = 0
    let resent = 0
    server.use(
      http.get('/api/alerts/notifications/overview', () => {
        reads += 1
        return reads === 2
          ? respondWith('alerts/notifications.overview')
          : HttpResponse.json({ code: 500, message: 'down' }, { status: 500 })
      }),
      http.post('/api/alerts/notifications/retry-failed', () => {
        resent += 1
        return HttpResponse.json({ code: 200, data: { scanned: 0, delivered: 0 } })
      }),
    )
    await renderAlerts('/alerts?tab=routing')

    expect(await screen.findByText(/通知路由概况暂不可用/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '重试失败投递' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新读取' }))
    expect(await screen.findByText('最近投递成功')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '重新读取' }))
    expect(await screen.findByText('刷新失败，以下为上次成功读取的数据。')).toBeInTheDocument()
    expect(screen.getByText('历史快照')).toBeInTheDocument()
    expect(screen.getByText('最近投递成功')).toBeInTheDocument()
    expect(resent).toBe(0)
  })

  it('a reading answered while an older one is still out is the one kept [C-A7-23]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    const gate = deferred()
    let reads = 0
    server.use(
      http.get('/api/alerts/notifications/overview', async () => {
        reads += 1
        if (reads === 2) {
          await gate.promise
          return answerWith('alerts/notifications.overview', (overview) => ({
            ...overview,
            summary: { ...objectAt(overview, 'summary'), recentSkipped: 1 },
          }))
        }
        return answerWith('alerts/notifications.overview', (overview) => ({
          ...overview,
          summary: { ...objectAt(overview, 'summary'), recentSkipped: reads * 100 },
        }))
      }),
    )
    await renderAlerts('/alerts?tab=routing')
    await screen.findByText('100')
    await user.click(screen.getByRole('button', { name: '重新读取' }))
    await user.click(screen.getByRole('button', { name: '重新读取' }))
    expect(await screen.findByText('300')).toBeInTheDocument()
    gate.release()
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })
    expect(screen.getByText('300')).toBeInTheDocument()
  })

  it('treats an overview without a summary as unavailable [C-A7-24]', async () => {
    serveAlerts()
    server.use(
      http.get('/api/alerts/notifications/overview', () => HttpResponse.json({ code: 200, data: { channels: [] } })),
    )
    await renderAlerts('/alerts?tab=routing')
    expect(await screen.findByText(/通知路由概况暂不可用/)).toBeInTheDocument()
  })

  it('without access hides everything it had, and recovers once allowed again [C-A7-27] [C-A7-28]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    let reads = 0
    server.use(
      http.get('/api/alerts/notifications/overview', () => {
        reads += 1
        return reads === 2
          ? HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 })
          : respondWith('alerts/notifications.overview')
      }),
    )
    await renderAlerts('/alerts?tab=routing')
    await screen.findByText('最近投递成功')

    await user.click(screen.getByRole('button', { name: '重新读取' }))

    expect(await screen.findByText('无权读取通知路由，请确认登录状态和访问权限。')).toBeInTheDocument()
    expect(screen.queryByText('最近投递成功')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '重新读取' })).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: '路由规则' })).not.toBeInTheDocument()
  })

  it('offers a retry only when healthy with a backlog, and reports it only when the outcome holds up [C-A7-26] [C-A7-31]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    let retried = 0
    server.use(
      http.get('/api/alerts/notifications/overview', () =>
        answerWith('alerts/notifications.overview', (overview) => ({
          ...overview,
          summary: { ...objectAt(overview, 'summary'), recentFailed: 2, retryBacklog: 2 },
        })),
      ),
      http.post('/api/alerts/notifications/retry-failed', () => {
        retried += 1
        return HttpResponse.json(
          retried === 1
            ? { code: 200, data: { scanned: 2, delivered: 3 } }
            : { code: 200, data: { scanned: 2, delivered: 1 } },
        )
      }),
    )
    await renderAlerts('/alerts?tab=routing')

    await user.click(await screen.findByRole('button', { name: '重试失败投递' }))
    expect(await screen.findByText('重试失败投递未完成，请稍后再试')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试失败投递' }))
    expect(await screen.findByText('已重试 2 条，成功 1 条')).toBeInTheDocument()
  })

  it('marks an in-app delivery read only when the backend confirms it [C-A7-25]', async () => {
    const user = userEvent.setup()
    serveAlerts()
    server.use(
      http.get('/api/alerts/notifications/overview', () =>
        answerWith('alerts/notifications.overview', (overview) => ({
          ...overview,
          deliveries: [{ ...firstDelivery(overview), deliveryStatus: 'DELIVERED' }],
        })),
      ),
      http.put('/api/alerts/notifications/34/read', () =>
        HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 }),
      ),
    )
    await renderAlerts('/alerts?tab=routing')

    await user.click(await screen.findByRole('button', { name: '已读' }))

    expect(await screen.findByText('当前账号无权执行此操作')).toBeInTheDocument()
    expect(screen.queryByText('通知已读')).not.toBeInTheDocument()
  })

  it('creates a routing rule with the backend’s defaults spelled out, and lists what was saved', async () => {
    const user = userEvent.setup()
    serveAlerts()
    let posted: unknown
    let rules: 'alerts/notifications.rules.empty' | 'saved' = 'alerts/notifications.rules.empty'
    server.use(
      http.post('/api/alerts/notifications/rules', async ({ request }) => {
        posted = await request.json()
        rules = 'saved'
        return respondWith('alerts/notifications.rule.saved')
      }),
      http.get('/api/alerts/notifications/rules', () =>
        rules === 'saved'
          ? HttpResponse.json({
              code: 200,
              data: [objectAt(sample('alerts/notifications.rule.saved').body, 'data')],
            })
          : respondWith(rules),
      ),
    )
    await renderAlerts('/alerts?tab=routing')
    expect(await screen.findByText(/还没有规则/)).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '新建规则' }))
    const dialog = await screen.findByRole('dialog', { name: '新建路由规则' })
    await user.click(within(dialog).getByRole('button', { name: '保存' }))
    expect(await within(dialog).findByText('请填写规则名称')).toBeInTheDocument()
    expect(posted).toBeUndefined()
    await user.type(within(dialog).getByRole('textbox', { name: '名称' }), '高危 Webhook')
    await user.click(within(dialog).getByRole('button', { name: '保存' }))

    expect(await screen.findByText('规则「高危 Webhook」已保存')).toBeInTheDocument()
    expect(posted).toEqual({
      name: '高危 Webhook',
      symbolPattern: '*',
      severityMin: 'HIGH',
      channel: 'WEBHOOK',
      enabled: true,
      quietHoursMuted: true,
      maxPerHour: 60,
    })
    expect(await screen.findByRole('cell', { name: '高危 Webhook' })).toBeInTheDocument()
  })
})
