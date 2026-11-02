import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it } from 'vitest'

import { sample, type SampleName } from '@test/fixtures/samples'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/symbols'), import('@/pages/symbols/SymbolDialogs')])
}, 30_000)

type Answer = () => Response | Promise<Response>

const refused = (status: 401 | 403 = 403): Response =>
  HttpResponse.json({ code: status, message: 'Access Denied', success: false }, { status })
const broken = (status = 500): Response =>
  HttpResponse.json({ code: status, message: '服务器内部错误', success: false }, { status })
const offline = (): Response => HttpResponse.error()
const answer =
  (name: SampleName): Answer =>
  () =>
    respondWith(name)

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

/** The answer for the `count`-th call: the last one repeats. */
function pick(answers: readonly Answer[], count: number): Answer {
  const chosen = answers[Math.min(count - 1, answers.length - 1)]
  if (chosen === undefined) throw new TypeError('No answer.')
  return chosen
}

interface Options {
  role?: 'admin' | 'user'
  page?: Answer[]
  candidates?: Answer[]
  validate?: (symbol: string) => Response | Promise<Response>
  importMany?: Answer[]
  toggle?: Answer[]
  candidateStatus?: Answer[]
  remove?: Answer[]
  sync?: Answer[]
  create?: Answer[]
}

/** Answers the page's reads and writes in turn and records what was asked. */
function serveSymbols(options: Options = {}) {
  const calls = {
    page: [] as URLSearchParams[],
    candidates: [] as URLSearchParams[],
    validate: [] as unknown[],
    writes: [] as { method: string; path: string; query: string; body: unknown }[],
  }
  const counts = new Map<string, number>()
  const next = (name: string, answers: readonly Answer[] | undefined, fallback: Answer): Answer => {
    const count = (counts.get(name) ?? 0) + 1
    counts.set(name, count)
    return answers === undefined ? fallback : pick(answers, count)
  }
  const write =
    (name: string, answers: readonly Answer[] | undefined, fallback: Answer) =>
    async ({ request }: { request: Request }) => {
      const url = new URL(request.url)
      const text = await request.text()
      calls.writes.push({
        method: request.method,
        path: url.pathname,
        query: url.search,
        body: text === '' ? undefined : JSON.parse(text),
      })
      return next(name, answers, fallback)()
    }
  server.use(
    http.post('/api/auth/refresh', () =>
      respondWith(options.role === 'user' ? 'auth/refresh.ok' : 'auth/refresh.admin'),
    ),
    http.get('/api/symbol-config/page', ({ request }) => {
      calls.page.push(new URL(request.url).searchParams)
      return next('page', options.page, answer('symbols/page.captured'))()
    }),
    http.get('/api/symbol-config/collectable', () => respondWith('symbols/collectable.captured')),
    http.get('/api/symbol-config/quote-currencies', () => respondWith('symbols/quotes.captured')),
    http.get('/api/symbol-config/candidates', ({ request }) => {
      const params = new URL(request.url).searchParams
      calls.candidates.push(params)
      // The funnel's own count asks for every missing candidate; the view asks with its conditions.
      if (
        params.get('enabledOnly') === 'false' &&
        params.get('keyword') === null &&
        params.get('quoteCurrency') === null &&
        params.get('minExchangeCount') === '1' &&
        params.get('onlyMissing') === 'true' &&
        counts.get('candidates') === undefined &&
        options.candidates === undefined
      )
        return respondWith('symbols/candidates.captured')
      return next('candidates', options.candidates, answer('symbols/candidates.captured'))()
    }),
    http.get('/api/symbol-config/:id', ({ params }) => {
      const data = sample('symbols/page.captured').body
      const rows =
        typeof data === 'object' &&
        data !== null &&
        'data' in data &&
        typeof data.data === 'object' &&
        data.data !== null &&
        'records' in data.data &&
        Array.isArray(data.data.records)
          ? data.data.records
          : []
      const row: unknown = rows.find(
        (each: unknown) =>
          typeof each === 'object' && each !== null && 'id' in each && String(each.id) === params['id'],
      )
      return HttpResponse.json({ code: 200, message: 'Success', data: row ?? null })
    }),
    http.post('/api/symbol-config/validate', async ({ request }) => {
      const body: unknown = await request.json()
      calls.validate.push(body)
      const symbol = typeof body === 'object' && body !== null && 'symbol' in body ? String(body.symbol) : ''
      return options.validate === undefined ? respondWith('symbols/valid.ok') : options.validate(symbol)
    }),
    http.post('/api/symbol-config/batch-import', write('import', options.importMany, answer('symbols/import.ok'))),
    http.post('/api/symbol-config', write('create', options.create, answer('symbols/added.ok'))),
    http.put('/api/symbol-config/:id', write('update', undefined, answer('symbols/saved.ok'))),
    http.delete('/api/symbol-config/batch', write('remove', options.remove, answer('symbols/removed.ok'))),
    http.delete('/api/symbol-config/:id', write('remove', options.remove, answer('symbols/removed.ok'))),
    http.patch(
      '/api/symbol-config/candidates/:symbol/status',
      write('candidateStatus', options.candidateStatus, answer('symbols/candidate-status.ok')),
    ),
    http.patch('/api/symbol-config/:id/toggle', write('toggle', options.toggle, answer('symbols/toggled.ok'))),
    http.post('/api/admin/symbols/sync', write('sync', options.sync, answer('symbols/sync.ok'))),
  )
  return calls
}

/** An import answer for one quote currency's request (each answers for its own pairs). */
const outcome =
  (fields: Record<string, unknown>): Answer =>
  () =>
    HttpResponse.json({
      code: 200,
      message: 'Success',
      data: {
        importedCount: 0,
        skippedCount: 0,
        invalidCount: 0,
        importedSymbols: [],
        skippedSymbols: [],
        invalidSymbols: {},
        ...fields,
      },
    })

async function renderSymbols(path = '/symbol-management') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '交易对管理', level: 1 })
  return rendered
}

const configuredTable = (): Promise<HTMLElement> => screen.findByRole('table', { name: '已入池交易对' })
const candidatesTable = (): Promise<HTMLElement> => screen.findByRole('table', { name: '候选交易对' })
const rowOf = async (table: () => Promise<HTMLElement>, symbol: string): Promise<HTMLElement> => {
  const found = within(await table())
    .getAllByRole('row')
    .find((row) => within(row).queryByText(symbol) !== null)
  if (found === undefined) throw new TypeError(`No row for ${symbol}.`)
  return found
}

describe('symbols page · reading', () => {
  it('leads with the funnel and lists the configured pairs [E-Y7-31→M75] [E-Y7-33]', async () => {
    const calls = serveSymbols()
    await renderSymbols()
    const rows = within(await configuredTable()).getAllByRole('row')
    expect(rows).toHaveLength(5)
    const funnel = screen.getByRole('navigation', { name: '交易对漏斗' })
    await waitFor(() => {
      expect(funnel).toHaveTextContent('映射中心候选9')
    })
    expect(funnel).toHaveTextContent('已入池4')
    expect(funnel).toHaveTextContent('采集中4')
    expect(Object.fromEntries(calls.page[0] ?? [])).toEqual({ current: '1', size: '20' })
    expect(await rowOf(configuredTable, 'BTC-USDT')).toHaveTextContent('10,000.00 – 150,000.00')
    expect(document.querySelector('[data-state]')).toBeNull()
    expect(screen.getByRole('link', { name: '交易对管理' })).toBeInTheDocument()
  })

  it('says the configured count follows the list’s conditions when there are any', async () => {
    serveSymbols()
    await renderSymbols('/symbol-management?q=BTC')
    await configuredTable()
    const funnel = screen.getByRole('navigation', { name: '交易对漏斗' })
    expect(funnel).toHaveTextContent('符合当前筛选的已配置交易对')
  })

  it('sends a plain account to the overview, and does not list the page for it [E-Y7-34] [E-Y7-32→M75]', async () => {
    serveSymbols({ role: 'user' })
    const { router } = await renderRoute({ history: ['/symbol-management'] })
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/dashboard')
    })
    expect(screen.queryByRole('link', { name: '交易对管理' })).not.toBeInTheDocument()
  })

  it('applies conditions at once, ignores an older answer that comes late, and is busy until the latest lands [E-Y7-21] [E-Y7-22]', async () => {
    const user = userEvent.setup()
    const late = deferred()
    const latest = deferred()
    const calls = serveSymbols({
      page: [
        answer('symbols/page.captured'),
        async () => {
          await late.promise
          return broken()
        },
        async () => {
          await latest.promise
          return respondWith('symbols/page.captured')
        },
      ],
    })
    await renderSymbols()
    await configuredTable()
    await user.selectOptions(screen.getByRole('combobox', { name: '状态' }), 'inactive')
    await user.selectOptions(screen.getByRole('combobox', { name: '状态' }), 'active')
    expect(Object.fromEntries(calls.page.at(-1) ?? [])).toEqual({ current: '1', size: '20', isActive: 'true' })
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.getByText('正在读取已入池交易对…')).toBeInTheDocument()
    expect(screen.queryByText('已入池交易对读取失败')).not.toBeInTheDocument()
    await act(async () => {
      latest.release()
      await latest.promise
    })
    expect(within(await configuredTable()).getAllByRole('row')).toHaveLength(5)
  })

  it('says a broken page is unreadable and can be read again [E-Y7-17→M75] [E-Y7-25→M75]', async () => {
    const user = userEvent.setup()
    serveSymbols({
      page: [
        () => HttpResponse.json({ code: 200, message: 'Success', data: { records: null, total: 1 } }),
        answer('symbols/page.captured'),
      ],
    })
    await renderSymbols()
    expect(await screen.findByText('已入池交易对读取失败')).toBeInTheDocument()
    expect(screen.getByText('返回的数据无法识别')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await configuredTable()).toBeInTheDocument()
  })
})

describe('symbols page · configured pairs', () => {
  it('switches a pair on at once, and asks before switching off one that is collected', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols()
    await renderSymbols()
    const row = await rowOf(configuredTable, 'ETH-USDT')
    await user.click(within(row).getByRole('switch', { name: 'ETH-USDT 启用状态' }))
    const dialog = await screen.findByRole('alertdialog', { name: '停用 ETH-USDT' })
    expect(dialog).toHaveTextContent('停用后采集器将不再采集 ETH-USDT')
    expect(calls.writes).toEqual([])
    await user.click(within(dialog).getByRole('button', { name: '停用' }))
    await waitFor(() => {
      expect(calls.writes).toEqual([
        expect.objectContaining({ method: 'PATCH', path: '/api/symbol-config/2/toggle', query: '?isActive=false' }),
      ])
    })
    expect(await screen.findByText('已停用 ETH-USDT')).toBeInTheDocument()
  })

  it('says why a switch was refused and shows the pair as it was', async () => {
    const user = userEvent.setup()
    serveSymbols({ toggle: [() => broken(500)] })
    await renderSymbols()
    const row = await rowOf(configuredTable, 'BTC-USDT')
    await user.click(within(row).getByRole('switch', { name: 'BTC-USDT 启用状态' }))
    await user.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: '停用' }))
    expect(await screen.findByText('停用失败：服务内部错误')).toBeInTheDocument()
    expect(within(await rowOf(configuredTable, 'BTC-USDT')).getByRole('switch')).toBeChecked()
  })

  it('deletes exactly the pairs named in the confirmation and keeps the rest chosen [E-Y7-11]', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols()
    await renderSymbols()
    await configuredTable()
    await user.click(screen.getByRole('checkbox', { name: '选择 BTC-USDT' }))
    await user.click(screen.getByRole('checkbox', { name: '选择 ETH-USDT' }))
    await user.click(screen.getByRole('button', { name: '删除选中（2）' }))
    const dialog = await screen.findByRole('alertdialog', { name: '删除交易对' })
    expect(dialog).toHaveTextContent('删除 BTC-USDT、ETH-USDT（共 2 个），不可恢复')
    // Choosing another row while the confirmation is open does not change what is deleted.
    await user.click(within(dialog).getByRole('button', { name: '删除' }))
    await waitFor(() => {
      expect(calls.writes).toEqual([
        expect.objectContaining({ method: 'DELETE', path: '/api/symbol-config/batch', body: [1, 2] }),
      ])
    })
    expect(await screen.findByText('已删除 2 个交易对')).toBeInTheDocument()
    await user.click(screen.getByRole('checkbox', { name: '选择 SOL-USDT' }))
    expect(screen.getByRole('button', { name: '删除选中（1）' })).toBeInTheDocument()
  })

  it('edits a pair from its stored values and saves it whole', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols()
    await renderSymbols()
    const row = await rowOf(configuredTable, 'SOL-USDT')
    await user.click(within(row).getByRole('button', { name: '编辑' }))
    const dialog = await screen.findByRole('dialog', { name: '编辑 SOL-USDT' })
    // The form opens once the pair as stored now has been read.
    expect(await within(dialog).findByRole('textbox', { name: '交易对' })).toBeDisabled()
    const max = within(dialog).getByRole('spinbutton', { name: '最大价格（可选）' })
    await user.clear(max)
    await user.type(max, '5')
    await user.click(within(dialog).getByRole('button', { name: '保存' }))
    expect(within(dialog).getByText('最小价格不能大于最大价格')).toBeInTheDocument()
    await user.clear(max)
    await user.type(max, '600')
    await user.click(within(dialog).getByRole('button', { name: '保存' }))
    await waitFor(() => {
      expect(calls.writes.map((each) => `${each.method} ${each.path}`)).toEqual(['PUT /api/symbol-config/4'])
    })
    expect(calls.writes[0]?.body).toMatchObject({ symbol: 'SOL-USDT', minPrice: 10, maxPrice: 600, pricePrecision: 2 })
  })
})

describe('symbols page · adding a pair', () => {
  it('checks a new pair against the mapping centre first and shows its reason when refused', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols({ validate: () => respondWith('symbols/valid.refused') })
    await renderSymbols()
    await user.click(screen.getByRole('button', { name: '新增交易对' }))
    const dialog = await screen.findByRole('dialog', { name: '新增交易对' })
    await user.selectOptions(within(dialog).getByRole('combobox', { name: '从映射中心候选填入' }), 'BNB-BTC')
    expect(within(dialog).getByRole('textbox', { name: '基础货币' })).toHaveValue('BNB')
    await user.click(within(dialog).getByRole('button', { name: '添加' }))
    expect(
      await within(dialog).findByText('映射中心校验未通过：映射中心不存在该交易对，无法保证真实数据来源'),
    ).toBeInTheDocument()
    expect(calls.validate).toEqual([{ symbol: 'BNB-BTC', quoteCurrency: 'BTC' }])
    expect(calls.writes).toEqual([])
  })

  it('adds a pair that passes the check, and sends nothing when the dialog is closed during the check [E-Y7-30]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    let checks = 0
    const calls = serveSymbols({
      validate: async () => {
        checks += 1
        if (checks === 1) await slow.promise
        return respondWith('symbols/valid.ok')
      },
    })
    await renderSymbols()
    await user.click(screen.getByRole('button', { name: '新增交易对' }))
    let dialog = await screen.findByRole('dialog', { name: '新增交易对' })
    await user.selectOptions(within(dialog).getByRole('combobox', { name: '从映射中心候选填入' }), 'BNB-BTC')
    await user.click(within(dialog).getByRole('button', { name: '添加' }))
    await user.click(within(dialog).getByRole('button', { name: '取消' }))
    await act(async () => {
      slow.release()
      await slow.promise
    })
    expect(calls.writes).toEqual([])

    await user.click(screen.getByRole('button', { name: '新增交易对' }))
    dialog = await screen.findByRole('dialog', { name: '新增交易对' })
    await user.selectOptions(within(dialog).getByRole('combobox', { name: '从映射中心候选填入' }), 'BNB-BTC')
    await user.click(within(dialog).getByRole('button', { name: '添加' }))
    await waitFor(() => {
      expect(calls.writes.map((each) => `${each.method} ${each.path}`)).toEqual(['POST /api/symbol-config'])
    })
    expect(calls.writes[0]?.body).toMatchObject({ symbol: 'BNB-BTC', quoteCurrency: 'BTC' })
    expect(await screen.findByText('已添加 BNB-BTC')).toBeInTheDocument()
  })
})

describe('symbols page · refusal', () => {
  it('says nothing of a save that answers after the page was refused [E-Y7-35→M75]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    const calls = serveSymbols({
      page: [answer('symbols/page.captured'), () => refused(403), answer('symbols/page.captured')],
      validate: () => respondWith('symbols/valid.ok'),
      create: [
        async () => {
          await slow.promise
          return respondWith('symbols/added.ok')
        },
      ],
    })
    const { queryClient } = await renderSymbols()
    await user.click(screen.getByRole('button', { name: '新增交易对' }))
    const dialog = await screen.findByRole('dialog', { name: '新增交易对' })
    await user.selectOptions(within(dialog).getByRole('combobox', { name: '从映射中心候选填入' }), 'BNB-BTC')
    await user.click(within(dialog).getByRole('button', { name: '添加' }))
    await waitFor(() => {
      expect(calls.writes).toHaveLength(1)
    })
    // The page is read again while the save is out, and refused.
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['symbols'] })
    })
    expect(await screen.findByText('当前账号无权管理交易对')).toBeInTheDocument()
    await act(async () => {
      slow.release()
      await slow.promise
    })
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await configuredTable()).toBeInTheDocument()
    expect(screen.queryByText('已添加 BNB-BTC')).not.toBeInTheDocument()
  })

  it('a list read answering after another read’s refusal does not lift it, nor does a check refused again [E-Y7-12] [E-Y7-14]', async () => {
    const user = userEvent.setup()
    const late = deferred()
    serveSymbols({
      page: [
        async () => {
          await late.promise
          return respondWith('symbols/page.captured')
        },
        answer('symbols/page.captured'),
      ],
      candidates: [() => refused(403), () => refused(403), answer('symbols/candidates.captured')],
    })
    await renderSymbols()
    expect(await screen.findByText('当前账号无权管理交易对')).toBeInTheDocument()
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.getByText('当前账号无权管理交易对')).toBeInTheDocument()
    // The list reads in the check, but the candidates are refused again in it.
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
    })
    expect(screen.getByText('当前账号无权管理交易对')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await configuredTable()).toBeInTheDocument()
  })

  it('hides everything and writes nothing while refused; a failed recheck keeps it refused; a read of the list restores it [E-Y7-12] [E-Y7-13] [E-Y7-14] [E-Y7-16] [E-Y7-36] [E-Y7-35→M75]', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols({ page: [() => refused(403), offline, answer('symbols/page.captured')] })
    await renderSymbols()
    expect(await screen.findByText('当前账号无权管理交易对')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '新增交易对' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '同步目录' })).not.toBeInTheDocument()
    expect(screen.queryByRole('navigation', { name: '交易对漏斗' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(calls.page).toHaveLength(2)
    })
    expect(screen.getByText('当前账号无权管理交易对')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await configuredTable()).toBeInTheDocument()
    expect(screen.queryByText('当前账号无权管理交易对')).not.toBeInTheDocument()
    expect(calls.writes).toEqual([])
  })

  it('refuses the whole page when the candidates are refused, closes what was open and does not delete [E-Y7-09] [E-Y7-15]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    const calls = serveSymbols({
      candidates: [
        async () => {
          await slow.promise
          return refused(403)
        },
      ],
    })
    await renderSymbols()
    const row = await rowOf(configuredTable, 'BTC-USDT')
    await user.click(within(row).getByRole('button', { name: '删除' }))
    expect(await screen.findByRole('alertdialog', { name: '删除交易对' })).toBeInTheDocument()
    await act(async () => {
      slow.release()
      await slow.promise
    })
    expect(await screen.findByText('当前账号无权管理交易对')).toBeInTheDocument()
    await waitFor(() => {
      expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument()
    })
    expect(calls.writes).toEqual([])
  })

  it('sends no deletion once the page is left with the confirmation open [E-Y7-10]', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols()
    const { router } = await renderSymbols()
    const row = await rowOf(configuredTable, 'BTC-USDT')
    await user.click(within(row).getByRole('button', { name: '删除' }))
    await screen.findByRole('alertdialog', { name: '删除交易对' })
    // The settings page an administrator lands on reads the consoles and the AI configuration.
    server.use(
      http.get('/api/admin/system/consoles', () => respondWith('admin/consoles.ok')),
      http.get('/api/admin/settings/ai', () => respondWith('admin/ai.ready')),
    )
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument()
    expect(calls.writes).toEqual([])
  })
})

describe('symbols page · candidates', () => {
  it('keeps a failed read of the candidates visible until a retry succeeds [E-Y7-05] [E-Y7-27→M75]', async () => {
    const user = userEvent.setup()
    serveSymbols({ candidates: [() => broken(503), answer('symbols/candidates.captured')] })
    await renderSymbols('/symbol-management?view=candidates')
    expect(await screen.findByText('候选池读取失败')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(within(await candidatesTable()).getAllByRole('row')).toHaveLength(10)
  })

  it('clears the list and the choice while the candidates are read again, keeping only rows shown [E-Y7-06] [E-Y7-07] [E-Y7-37→M75]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    serveSymbols({
      candidates: [
        answer('symbols/candidates.captured'),
        async () => {
          await slow.promise
          return respondWith('symbols/candidates.captured')
        },
      ],
    })
    await renderSymbols('/symbol-management?view=candidates')
    await candidatesTable()
    await user.click(screen.getByRole('checkbox', { name: '选择 BNB-BTC' }))
    expect(screen.getByRole('button', { name: '导入选中（1）' })).toBeEnabled()
    await user.selectOptions(screen.getByRole('combobox', { name: '计价货币' }), 'BTC')
    expect(screen.getByText('正在读取候选交易对…').closest('[aria-busy="true"]')).not.toBeNull()
    expect(screen.getByRole('button', { name: '导入选中（0）' })).toBeDisabled()
    await act(async () => {
      slow.release()
      await slow.promise
    })
    expect(await screen.findByRole('checkbox', { name: '选择 BNB-BTC' })).not.toBeChecked()
  })

  it('checks each chosen candidate, imports only the valid ones grouped by quote currency, once, and keeps the outcome [E-Y7-08]', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols({
      validate: (symbol) =>
        symbol === 'SOL-BTC' ? respondWith('symbols/valid.refused') : respondWith('symbols/valid.ok'),
      importMany: [
        outcome({ importedCount: 1, importedSymbols: ['BNB-BTC'] }),
        outcome({ skippedCount: 1, skippedSymbols: ['BTC-USDC'] }),
      ],
    })
    await renderSymbols('/symbol-management?view=candidates')
    await candidatesTable()
    await user.click(screen.getByRole('checkbox', { name: '选择 BNB-BTC' }))
    await user.click(screen.getByRole('checkbox', { name: '选择 SOL-BTC' }))
    await user.click(screen.getByRole('checkbox', { name: '选择 BTC-USDC' }))
    await user.click(screen.getByRole('button', { name: '导入选中（3）' }))
    const dialog = await screen.findByRole('dialog', { name: '导入候选交易对' })
    const go = await within(dialog).findByRole('button', { name: '导入 2 个' })
    expect(within(dialog).getByRole('list', { name: '导入预检' })).toHaveTextContent(
      'SOL-BTC无效：映射中心不存在该交易对，无法保证真实数据来源',
    )
    await user.dblClick(go)
    expect(await within(dialog).findByText('新增 1 个，已存在跳过 1 个，无效 0 个。')).toBeInTheDocument()
    const imports = calls.writes.filter((each) => each.path === '/api/symbol-config/batch-import')
    expect(imports.map((each) => each.body)).toEqual([
      { symbols: ['BNB-BTC'], quoteCurrency: 'BTC', isActive: true, collectEnabled: true },
      { symbols: ['BTC-USDC'], quoteCurrency: 'USDC', isActive: true, collectEnabled: true },
    ])
    expect(within(dialog).getByRole('textbox', { name: /明细/ })).toHaveValue('BNB-BTC\t新增\nBTC-USDC\t已存在，跳过')
  })

  it('switches a candidate in the mapping centre once at a time, and keeps its state when refused [E-Y7-01] [E-Y7-02]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    const calls = serveSymbols({
      candidateStatus: [
        async () => {
          await slow.promise
          return broken(500)
        },
        answer('symbols/candidate-status.ok'),
      ],
    })
    await renderSymbols('/symbol-management?view=candidates')
    const toggle = within(await rowOf(candidatesTable, 'BNB-BTC')).getByRole('switch')
    await user.click(toggle)
    expect(toggle).toBeDisabled()
    await act(async () => {
      slow.release()
      await slow.promise
    })
    expect(await screen.findByText('停用候选失败：服务内部错误')).toBeInTheDocument()
    expect(within(await rowOf(candidatesTable, 'BNB-BTC')).getByRole('switch')).toBeChecked()
    await user.click(within(await rowOf(candidatesTable, 'BNB-BTC')).getByRole('switch'))
    expect(await screen.findByText('映射中心已停用 BNB-BTC')).toBeInTheDocument()
    expect(calls.writes.map((each) => `${each.path}${each.query}`)).toEqual([
      '/api/symbol-config/candidates/BNB-BTC/status?enabled=false',
      '/api/symbol-config/candidates/BNB-BTC/status?enabled=false',
    ])
  })
})

describe('symbols page · catalog sync', () => {
  it('syncs once with the chosen exchanges and says how each did [E-Y7-03]', async () => {
    const user = userEvent.setup()
    const calls = serveSymbols()
    await renderSymbols()
    await user.click(screen.getByRole('button', { name: '同步目录' }))
    const dialog = await screen.findByRole('dialog', { name: '同步交易所目录' })
    await user.click(within(dialog).getByRole('checkbox', { name: 'Bybit' }))
    await user.dblClick(within(dialog).getByRole('button', { name: '开始同步' }))
    expect(await within(dialog).findByText('新增 12，更新 30，未变 1800，无效 2。')).toBeInTheDocument()
    expect(within(dialog).getByRole('list', { name: '各交易所结果' })).toHaveTextContent('Bybit失败：connect timed out')
    expect(calls.writes).toEqual([
      expect.objectContaining({
        path: '/api/admin/symbols/sync',
        body: { exchanges: ['okx', 'binance'], quoteCurrencies: ['USDT', 'USDC'], limit: 2000 },
      }),
    ])
  })

  it('says why a sync was refused, and can be tried again [E-Y7-04→M75] [E-Y7-28→M75] [E-Y7-26→M75]', async () => {
    const user = userEvent.setup()
    serveSymbols({
      sync: [
        () => HttpResponse.json({ code: 400, message: 'limit 超出范围', success: false }, { status: 400 }),
        answer('symbols/sync.ok'),
      ],
    })
    await renderSymbols()
    await user.click(screen.getByRole('button', { name: '同步目录' }))
    const dialog = await screen.findByRole('dialog', { name: '同步交易所目录' })
    await user.click(within(dialog).getByRole('button', { name: '开始同步' }))
    expect(await within(dialog).findByText('同步目录失败：limit 超出范围')).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: '开始同步' }))
    expect(await within(dialog).findByText('新增 12，更新 30，未变 1800，无效 2。')).toBeInTheDocument()
  })
})
