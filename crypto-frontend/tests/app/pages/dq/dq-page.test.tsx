import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'

import { sample, type SampleName } from '@test/fixtures/samples'
import { measureSnapshot } from '@test/fixtures/dq-control'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { fakeRealtime } from '@test/realtime'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/dq')])
}, 30_000)

afterEach(() => {
  vi.useRealTimers()
})

type Json = Record<string, unknown>
const isJson = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value)

/** The `data` of a sample, with `change` applied. */
function dataOf(name: SampleName, change: (data: Json) => Json = (data) => data): Json {
  const { body } = sample(name)
  const data = isJson(body) ? body['data'] : undefined
  if (!isJson(data)) throw new TypeError(`${name} has no data.`)
  return change(data)
}

const ok = (data: Json): Response => HttpResponse.json({ code: 200, message: 'Success', data })
const refused = (status: 401 | 403): Response =>
  HttpResponse.json({ code: status, message: 'Access Denied', success: false }, { status })
const broken = (status = 500): Response =>
  HttpResponse.json({ code: status, message: '服务器内部错误', success: false }, { status })

type Answer = () => Response | Promise<Response>

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

const captured = (): Response => ok(dataOf('dq/quarantine.captured'))
/** The captured workbench with one part of the control plane as a write's answer left it. */
const capturedWith = (part: 'manualOverride' | 'acknowledgement', answer: SampleName) => (): Response =>
  ok(dataOf('dq/quarantine.captured', (data) => ({ ...data, [part]: dataOf(answer) })))
const withRows = (): Response => ok(dataOf('dq/quarantine.ok'))

interface Options {
  workbench?: Answer[]
  autonomy?: Answer[]
  suspects?: Answer[]
  /** The signed-in account: an operator (ROLE_OPS) or a plain user. */
  role?: 'ops' | 'user'
  writes?: Partial<Record<'manual' | 'release' | 'ack', Answer>>
}

/** The answer for the `count`-th read: the last one repeats. */
function pick(answers: Answer[], count: number): Answer {
  const answer = answers[Math.min(count - 1, answers.length - 1)]
  if (answer === undefined) throw new TypeError('No answer.')
  return answer
}

/** Answers each read in turn (the last repeating) and records the reads and writes. */
function serveDq(options: Options = {}) {
  const workbenchReads: URLSearchParams[] = []
  const suspectReads: URLSearchParams[] = []
  const writes: { path: string; body: unknown }[] = []
  let autonomyReads = 0
  const workbench = options.workbench ?? [captured]
  const autonomy = options.autonomy ?? [() => ok(dataOf('dq/autonomy.captured'))]
  const suspects = options.suspects ?? [() => ok(dataOf('dq/suspect.ok'))]
  const write =
    (kind: 'manual' | 'release' | 'ack', sampleName: SampleName) =>
    async ({ request }: { request: Request }) => {
      writes.push({ path: new URL(request.url).pathname, body: await request.json() })
      return (options.writes?.[kind] ?? (() => respondWith(sampleName)))()
    }
  server.use(
    http.post('/api/auth/refresh', () => respondWith(options.role === 'ops' ? 'auth/refresh.ops' : 'auth/refresh.ok')),
    http.get('/api/analysis/dq/quarantine', ({ request }) => {
      workbenchReads.push(new URL(request.url).searchParams)
      return pick(workbench, workbenchReads.length)()
    }),
    http.get('/api/monitor/dq/autonomy', () => {
      autonomyReads += 1
      return pick(autonomy, autonomyReads)()
    }),
    http.get('/api/monitor/dq/suspect', ({ request }) => {
      suspectReads.push(new URL(request.url).searchParams)
      return pick(suspects, suspectReads.length)()
    }),
    http.post('/api/monitor/dq/remediation/manual', write('manual', 'dq/override.ok')),
    http.post('/api/monitor/dq/remediation/manual/release', write('release', 'dq/release.ok')),
    http.post('/api/monitor/dq/incident/ack', write('ack', 'dq/acknowledge.ok')),
  )
  return { workbenchReads, suspectReads, writes, autonomyReads: () => autonomyReads }
}

async function renderDq(path = '/dq-quarantine') {
  const realtime = fakeRealtime()
  const rendered = await renderRoute({ history: [path], platform: { realtime: realtime.open } })
  await screen.findByRole('heading', { name: '质量隔离台', level: 1 })
  return { ...rendered, realtime }
}

const verdict = (): Promise<HTMLElement> =>
  screen.findByRole('heading', { level: 2, name: /需要|无需|生效中|未知|等待执行核对|处置计划已下发|证据待核对/ })
const band = (): HTMLElement => screen.getByRole('region', { name: '处置状态' })
const rowsTable = (): Promise<HTMLElement> => screen.findByRole('table', { name: '隔离明细' })
const cell = (term: string): HTMLElement => {
  const label = within(band()).getByText(term)
  const holder = label.parentElement
  if (holder === null) throw new TypeError(`${term} has no cell.`)
  return holder
}

/** A pushed quarantine event (`DqRejectedTradeEvent`). */
const pushedRow = (fields: Json = {}): Json => ({
  stdSymbol: 'XRP-USDT',
  sourceExchange: 'okx',
  sourceSymbol: 'XRP-USDT',
  reasonCode: 'SEQ_GAP',
  reasonDetail: 'sequence gap 4',
  stage: 'DWD_ETL',
  dqScore: 0.3,
  latencyMs: 120,
  quarantinedAt: Date.parse('2026-10-27T08:30:00Z'),
  eventTime: Date.parse('2026-10-27T08:29:59Z'),
  ...fields,
})

describe('dq page · reading', () => {
  it.each(['UNKNOWN', 'STARTING'])(
    'shows the original deadline while %s evidence needs verification',
    async (status) => {
      const expireAt = Date.now() + 120_000
      serveDq({
        workbench: [
          () =>
            ok(
              dataOf('dq/quarantine.captured', (data) => ({
                ...data,
                incident: { status, operatorActionRequired: false },
                remediation: measureSnapshot([
                  {
                    kind: 'SUPPRESS_SYMBOLS',
                    exchange: 'BINANCE',
                    suppressedSymbols: ['BTC-USDT'],
                    issuedAt: expireAt - 180_000,
                    expireAt,
                  },
                ]),
                manualOverride: { active: false },
                acknowledgement: { active: true },
              })),
            ),
        ],
      })
      await renderDq()
      expect(await screen.findByRole('heading', { name: '证据待核对，已有处置保留至到期' })).toBeInTheDocument()
      const measures = screen.getByRole('list', { name: '逐项处置期限' })
      expect(measures).toHaveTextContent('Binance · 抑制交易对 BTC-USDT')
      expect(measures.querySelector(`time[datetime="${new Date(expireAt).toISOString()}"]`)).toBeInTheDocument()
      expect(screen.queryByText('自动处置生效中，无需人工操作')).not.toBeInTheDocument()
    },
  )

  it('leads with whether someone has to act, then the six parts of the control plane [E-Q7-01→M73] [E-Q7-04→M73]', async () => {
    const served = serveDq()
    await renderDq()
    // While reading, the page says so and is busy.
    expect(screen.getByText('正在读取质量隔离数据').closest('[aria-busy="true"]')).not.toBeNull()

    expect(await verdict()).toHaveTextContent('需要确认事件')
    expect(screen.getByText(/事件观察 · 源健康 退化，覆盖率 30.8%，退化交易对 9 个/)).toBeInTheDocument()
    expect(cell('自动升级态')).toHaveTextContent('观察')
    expect(cell('事件生命周期')).toHaveTextContent('待处理待确认 / 处置')
    expect(cell('自动处置')).toHaveTextContent('无稳定')
    expect(cell('采集执行闭环')).toHaveTextContent('通过采集器已执行')
    expect(cell('人工接管')).toHaveTextContent('自动未接管')
    expect(cell('事件确认')).toHaveTextContent('待确认待人工确认')
    expect(document.querySelector('[data-state]')).toBeNull()

    expect(screen.getByText('最近窗口内暂无隔离事件。')).toBeInTheDocument()
    expect(screen.getByRole('region', { name: '24 小时态势' })).toHaveTextContent('24 小时隔离0')
    expect(screen.getByText('最近窗口内暂无隔离原因统计。')).toBeInTheDocument()
    expect(screen.getByRole('region', { name: '自治闭环校验' })).toHaveTextContent('采集角色主节点')
    expect(Object.fromEntries(served.workbenchReads[0] ?? [])).toEqual({ limit: '120' })
  })

  it('lists quarantined rows with their reason in words and opens one’s full record', async () => {
    const user = userEvent.setup()
    serveDq({ workbench: [withRows] })
    await renderDq()
    const rows = within(await rowsTable()).getAllByRole('row')
    expect(rows).toHaveLength(4)
    expect(rows[1]).toHaveTextContent('BTC-USDT')
    expect(rows[1]).toHaveTextContent('延迟突增')
    expect(rows[2]).toHaveTextContent('0.000')

    await user.click(screen.getByRole('button', { name: '查看 ETH-USDT 的隔离详情' }))
    const detail = screen.getByRole('region', { name: '隔离详情' })
    expect(detail).toHaveTextContent('价格无效（INVALID_PRICE）：价格缺失、非正数或无法解析。')
    expect(detail).toHaveTextContent('成交 ID8810021')
    expect(detail).toHaveTextContent('原始交易对ETHUSDT')
  })

  it('keeps the last snapshot when a refresh fails, says that pushes do not update it, and drops the notice once a read succeeds [E-Q7-13] [E-Q7-14] [E-Q7-15] [E-Q7-16]', async () => {
    const user = userEvent.setup()
    const served = serveDq({ workbench: [withRows, () => broken(503), withRows] })
    const { realtime } = await renderDq()
    await rowsTable()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    await user.click(screen.getByRole('button', { name: '刷新' }))
    expect(await screen.findByText('刷新失败')).toBeInTheDocument()
    expect(screen.getByText(/实时事件不代表汇总已更新/)).toBeInTheDocument()
    expect(within(await rowsTable()).getAllByRole('row')).toHaveLength(4)
    // A push does not count as a read: the time of the last read stays as it was.
    const readAt = screen.getByText(/^最近读取/).textContent
    act(() => {
      realtime.deliver('/topic/dq-quarantine', pushedRow())
    })
    expect(within(await rowsTable()).getAllByRole('row')).toHaveLength(5)
    expect(screen.getByText(/^最近读取/)).toHaveTextContent(readAt ?? '')

    await user.click(screen.getByRole('button', { name: '重试' }))
    await waitFor(() => {
      expect(screen.queryByText('刷新失败')).not.toBeInTheDocument()
    })
    expect(served.workbenchReads).toHaveLength(3)
  })

  it('without a snapshot, a failed read is an error to retry [E-Q7-13]', async () => {
    const user = userEvent.setup()
    serveDq({ workbench: [() => broken(500), captured] })
    await renderDq()
    expect(await screen.findByText('质量隔离数据读取失败')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await verdict()).toHaveTextContent('需要确认事件')
  })

  it('reads a business 403 in a 200 envelope as a refusal, and a code other than 200 as a failure [E-Q7-48]', async () => {
    serveDq({ workbench: [() => HttpResponse.json({ code: 403, message: 'Access Denied' })] })
    await renderDq()
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
  })

  it('reads a 204 code as a failure, not as an answer [E-Q7-48]', async () => {
    serveDq({ workbench: [() => HttpResponse.json({ code: 204, message: 'No Content' })] })
    await renderDq()
    expect(await screen.findByText('质量隔离数据读取失败')).toBeInTheDocument()
  })

  it('reads a broken answer as unreadable rather than as a calm state [E-Q7-49]', async () => {
    serveDq({
      workbench: [
        () => ok(dataOf('dq/quarantine.captured', (data) => ({ ...data, remediation: { active: 'false' } }))),
      ],
    })
    await renderDq()
    expect(await screen.findByText('质量隔离数据读取失败')).toBeInTheDocument()
    expect(screen.getByText('返回的数据无法识别')).toBeInTheDocument()
  })
})

describe('dq page · conditions', () => {
  it('applies a condition at once and asks for exactly it; a top reason changes only the reason [E-Q7-38→M73] [E-Q7-40]', async () => {
    const user = userEvent.setup()
    const served = serveDq({ workbench: [withRows] })
    await renderDq('/dq-quarantine?symbol=BTC-USDT')
    await rowsTable()
    await user.click(
      within(screen.getByRole('list', { name: 'Top 隔离原因' })).getByRole('button', { name: /价格无效/ }),
    )
    await waitFor(() => {
      expect(Object.fromEntries(served.workbenchReads.at(-1) ?? [])).toEqual({
        limit: '120',
        symbol: 'BTC-USDT',
        reasonCode: 'INVALID_PRICE',
      })
    })
    await user.selectOptions(screen.getByRole('combobox', { name: '交易所' }), 'okx')
    await waitFor(() => {
      expect(Object.fromEntries(served.workbenchReads.at(-1) ?? [])).toEqual({
        limit: '120',
        symbol: 'BTC-USDT',
        exchange: 'okx',
        reasonCode: 'INVALID_PRICE',
      })
    })
    // Every reason the pipeline uses can be chosen, not only the top five.
    expect(within(screen.getByRole('combobox', { name: '原因' })).getAllByRole('option')).toHaveLength(15)
  })

  it('shows nothing of the previous condition’s rows while the new one is read, and a late answer for it is ignored [E-Q7-39] [E-Q7-09]', async () => {
    const user = userEvent.setup()
    const late = deferred()
    serveDq({
      workbench: [
        withRows,
        async () => {
          await late.promise
          return withRows()
        },
        captured,
      ],
    })
    await renderDq()
    await rowsTable()
    await user.selectOptions(screen.getByRole('combobox', { name: '交易所' }), 'okx')
    expect(screen.queryByRole('table', { name: '隔离明细' })).not.toBeInTheDocument()
    await user.selectOptions(screen.getByRole('combobox', { name: '交易所' }), 'bybit')
    expect(await screen.findByText('当前条件没有匹配的隔离事件。')).toBeInTheDocument()
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.getByText('当前条件没有匹配的隔离事件。')).toBeInTheDocument()
    expect(screen.queryByText('BTC-USDT', { selector: 'button' })).not.toBeInTheDocument()
  })
})

describe('dq page · realtime', () => {
  it('does not certify a write with the first autonomy request that started before it, even if that response arrives later', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    const user = userEvent.setup()
    const oldCheck = deferred()
    const served = serveDq({
      role: 'ops',
      workbench: [captured, capturedWith('acknowledgement', 'dq/acknowledge.ok')],
      autonomy: [
        async () => {
          await oldCheck.promise
          return ok(dataOf('dq/autonomy.captured'))
        },
        () => ok(dataOf('dq/autonomy.captured')),
      ],
    })
    await renderDq()
    await verdict()
    await waitFor(() => expect(served.autonomyReads()).toBe(1))
    await user.click(screen.getByRole('button', { name: '确认事件' }))
    const dialog = await screen.findByRole('dialog', { name: '确认事件' })
    await user.type(within(dialog).getByRole('textbox', { name: /确认说明/ }), '已接手')
    await user.click(within(dialog).getByRole('button', { name: '确认事件' }))
    await screen.findByText('已确认当前事件')
    await act(async () => {
      oldCheck.release()
      await oldCheck.promise
    })
    await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('操作后状态待核对，旧执行结果不代表本次操作'))
    expect(served.autonomyReads()).toBe(1)
    expect(cell('采集执行闭环')).not.toHaveTextContent('采集器已执行')
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('采集器已执行'))
    expect(served.autonomyReads()).toBe(2)
    expect(served.writes).toHaveLength(1)
  })

  it('does not let a late older full push replace the newer REST measure snapshot', async () => {
    const now = Date.now()
    const current = measureSnapshot(
      [{ kind: 'REDUCE_LOAD', exchange: '', suppressedSymbols: [], issuedAt: now - 1000, expireAt: now + 300_000 }],
      { evaluatedAt: now },
    )
    const older = measureSnapshot(
      [
        {
          kind: 'SUPPRESS_SYMBOLS',
          exchange: 'BINANCE',
          suppressedSymbols: ['BTC-USDT'],
          issuedAt: now - 2000,
          expireAt: now + 180_000,
        },
      ],
      { evaluatedAt: now - 1000 },
    )
    serveDq({
      workbench: [
        () =>
          ok(
            dataOf('dq/quarantine.captured', (data) => ({
              ...data,
              incident: { status: 'ALERT', lifecycleStatus: 'MITIGATING' },
              remediation: current,
              manualOverride: { active: false },
              acknowledgement: { active: true },
            })),
          ),
      ],
    })
    const { realtime } = await renderDq()
    const measures = await screen.findByRole('list', { name: '逐项处置期限' })
    expect(measures).toHaveTextContent('各交易所 · 全局降载')
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    act(() => {
      realtime.deliver('/topic/dq-quarantine/incident', {
        status: 'WATCH',
        lifecycleStatus: 'CLOSED',
        remediation: older,
        manualOverride: { active: true },
        acknowledgement: { active: false },
      })
    })
    expect(measures).toHaveTextContent('各交易所 · 全局降载')
    expect(measures).not.toHaveTextContent('BTC-USDT')
    expect(cell('自动升级态')).toHaveTextContent('告警')
    expect(cell('事件生命周期')).toHaveTextContent('处置中')
    expect(cell('人工接管')).toHaveTextContent('自动')
    expect(cell('事件确认')).toHaveTextContent('已确认')
    act(() => {
      realtime.deliver('/topic/dq-quarantine/incident', {
        status: 'ALERT',
        lifecycleStatus: 'RECOVERING',
        remediation: { reason: 'latest' },
      })
    })
    expect(cell('事件生命周期')).toHaveTextContent('恢复中')
  })

  it('requires a new execution check after a plan push, and stops using that check when refresh fails', async () => {
    const user = userEvent.setup()
    const issuedAt = Date.now()
    const plan = measureSnapshot([
      {
        kind: 'SUPPRESS_SYMBOLS',
        exchange: 'BINANCE',
        suppressedSymbols: ['BTC-USDT'],
        issuedAt,
        expireAt: issuedAt + 300_000,
      },
    ])
    const currentRead = () => ok(dataOf('dq/quarantine.captured', (data) => ({ ...data, remediation: plan })))
    serveDq({
      workbench: [captured, currentRead],
      autonomy: [
        () => ok(dataOf('dq/autonomy.captured')),
        () =>
          ok(
            dataOf('dq/autonomy.captured', (data) => ({
              ...data,
              remediationActive: true,
              observedDqRemediation: plan,
              evaluatedAt: issuedAt + 1,
            })),
          ),
        () => broken(),
      ],
    })
    const { realtime } = await renderDq()
    await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('采集器已执行'))
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    act(() => {
      realtime.deliver('/topic/dq-quarantine/incident', { status: 'WATCH', remediation: plan })
    })
    expect(cell('采集执行闭环')).toHaveTextContent('计划已变化，等待本次执行核对')
    expect(cell('采集执行闭环')).not.toHaveTextContent('采集器已执行')
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('采集器已执行'))
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('暂不可用自治校验读取失败'))
    expect(screen.getByText('自治校验暂不可用。')).toBeInTheDocument()
    expect(cell('采集执行闭环')).not.toHaveTextContent('采集器已执行')
  })

  it('does not reuse a pre-expiry PASS after only the clock crosses a measure deadline', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] })
    vi.setSystemTime(Date.parse('2026-12-01T00:00:00Z'))
    const issuedAt = Date.now()
    const plan = measureSnapshot([
      {
        kind: 'SUPPRESS_SYMBOLS',
        exchange: 'BINANCE',
        suppressedSymbols: ['BTC-USDT'],
        issuedAt,
        expireAt: issuedAt + 30_000,
      },
    ])
    const served = serveDq({
      workbench: [() => ok(dataOf('dq/quarantine.captured', (data) => ({ ...data, remediation: plan })))],
      autonomy: [
        () =>
          ok(
            dataOf('dq/autonomy.captured', (data) => ({ ...data, observedDqRemediation: plan, evaluatedAt: issuedAt })),
          ),
      ],
    })
    await renderDq()
    await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('采集器已执行'))
    await act(async () => {
      vi.advanceTimersByTime(31_000)
    })
    expect(await verdict()).toHaveTextContent('处置期限已过，等待执行核对')
    expect(cell('采集执行闭环')).not.toHaveTextContent('采集器已执行')
    expect(screen.getByRole('list', { name: '逐项处置期限' })).toHaveTextContent('期限已过，等待执行核对')
    expect(served.autonomyReads()).toBe(1)
  })

  it('subscribes to both DQ topics and says so; a pushed row goes on top, a pushed incident changes the answer [E-Q7-06→M73] [E-Q7-07] [E-Q7-08] [E-Q7-51]', async () => {
    serveDq({ workbench: [withRows] })
    const { realtime } = await renderDq()
    await rowsTable()
    expect(screen.getByText('实时推送未连接，每 60 秒读取一次')).toBeInTheDocument()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(realtime.subscribed()).toEqual(
        expect.arrayContaining(['/topic/dq-quarantine', '/topic/dq-quarantine/incident']),
      )
    })
    expect(screen.getByText('已连接并订阅 DQ 推送，每 60 秒核对一次汇总')).toBeInTheDocument()
    expect(screen.getByText('最近 DQ 推送 尚未收到')).toBeInTheDocument()

    act(() => {
      realtime.deliver('/topic/dq-quarantine', pushedRow())
    })
    const rows = within(await rowsTable()).getAllByRole('row')
    expect(rows[1]).toHaveTextContent('XRP-USDT实时')
    expect(rows[1]).toHaveTextContent('序列缺口')
    expect(screen.queryByText('最近 DQ 推送 尚未收到')).not.toBeInTheDocument()

    act(() => {
      realtime.deliver('/topic/dq-quarantine/incident', {
        type: 'DQ_INCIDENT',
        status: 'ALERT',
        statusReason: 'quarantineBurst=21/20',
        manualOverride: {
          active: true,
          action: 'SUPPRESS_SYMBOLS',
          exchange: 'BINANCE',
          operator: 'ops-amy',
          expireAt: Date.now() + 30 * 60_000,
        },
      })
    })
    expect(await verdict()).toHaveTextContent(/人工接管生效中，剩余 (30|31) 分钟/)
    expect(cell('自动升级态')).toHaveTextContent('告警隔离激增 21/20')
    expect(cell('人工接管')).toHaveTextContent('抑制交易对Binance / ops-amy')
  })

  it('drops a pushed incident with a broken part, whole [E-Q7-42]', async () => {
    serveDq()
    const { realtime } = await renderDq()
    await verdict()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    act(() => {
      realtime.deliver('/topic/dq-quarantine/incident', { status: 'ALERT', remediation: { active: 'false' } })
    })
    expect(cell('自动升级态')).toHaveTextContent('观察')
  })

  it('lets a push that arrives while a read is under way win over that read’s older values [E-Q7-43]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    serveDq({
      workbench: [
        captured,
        async () => {
          await slow.promise
          return captured()
        },
      ],
    })
    const { realtime } = await renderDq()
    await verdict()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    await user.click(screen.getByRole('button', { name: '刷新' }))
    act(() => {
      realtime.deliver('/topic/dq-quarantine/incident', {
        status: 'WATCH',
        lifecycleStatus: 'RECOVERING',
        remediation: measureSnapshot(
          [
            {
              kind: 'SUPPRESS_SYMBOLS',
              exchange: 'BINANCE',
              suppressedSymbols: ['BTC-USDT'],
              issuedAt: Date.now(),
              expireAt: Date.now() + 60_000,
            },
          ],
          { reason: 'latest' },
        ),
      })
    })
    await act(async () => {
      slow.release()
      await slow.promise
    })
    await waitFor(() => {
      expect(cell('事件生命周期')).toHaveTextContent('恢复中')
    })
    expect(cell('自动处置')).toHaveTextContent('抑制交易对')
  })

  it('keeps pushes only for the condition they came under, and only those that meet it [E-Q7-45]', async () => {
    const user = userEvent.setup()
    serveDq({ workbench: [withRows] })
    const { realtime } = await renderDq()
    await rowsTable()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    act(() => {
      realtime.deliver('/topic/dq-quarantine', pushedRow())
    })
    expect(within(await rowsTable()).getAllByRole('row')).toHaveLength(5)
    await user.selectOptions(screen.getByRole('combobox', { name: '交易所' }), 'binance')
    await waitFor(() => {
      expect(screen.queryByText('XRP-USDT', { exact: false })).not.toBeInTheDocument()
    })
    act(() => {
      realtime.deliver('/topic/dq-quarantine', pushedRow({ stdSymbol: 'DOGE-USDT' }))
    })
    expect(screen.queryByText(/DOGE-USDT/)).not.toBeInTheDocument()
  })

  it('keeps pushed rows through a failed refresh but drops them when the account is refused [E-Q7-46]', async () => {
    const user = userEvent.setup()
    serveDq({ workbench: [withRows, () => broken(503), () => refused(403), withRows] })
    const { realtime } = await renderDq()
    await rowsTable()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    act(() => {
      realtime.deliver('/topic/dq-quarantine', pushedRow())
    })
    await user.click(screen.getByRole('button', { name: '刷新' }))
    expect(await screen.findByText('刷新失败')).toBeInTheDocument()
    expect(within(await rowsTable()).getByText(/XRP-USDT/)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '隔离明细' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    const rows = within(await rowsTable()).getAllByRole('row')
    expect(rows).toHaveLength(4)
    expect(screen.queryByText(/XRP-USDT/, { selector: 'button' })).not.toBeInTheDocument()
  })
})

describe('dq page · refusal', () => {
  it('a recheck lifts the refusal only when both reads succeed in it: the workbench read before the refusal does not count [E-Q7-27]', async () => {
    const user = userEvent.setup()
    serveDq({
      role: 'ops',
      workbench: [captured, () => broken(503), captured],
      autonomy: [() => refused(403), () => ok(dataOf('dq/autonomy.captured'))],
    })
    await renderDq()
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    // The autonomy check reads again but the workbench fails: the first workbench read proves nothing.
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
    })
    expect(screen.getByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '处置状态' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await verdict()).toHaveTextContent('需要确认事件')
  })

  it('hides everything, subscribes to nothing, writes nothing and is not polled while refused; a later failure keeps it refused; a read restores it [E-Q7-17] [E-Q7-23] [E-Q7-24] [E-Q7-25] [E-Q7-26] [E-Q7-27] [E-Q7-28] [E-Q7-30]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const user = userEvent.setup()
    const served = serveDq({ role: 'ops', workbench: [() => refused(403), () => broken(503), captured] })
    const { realtime } = await renderDq()
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    act(() => {
      realtime.connect()
    })
    expect(screen.queryByRole('region', { name: '处置状态' })).not.toBeInTheDocument()
    expect(screen.queryByRole('table', { name: '隔离明细' })).not.toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '筛选条件' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '人工接管' })).not.toBeInTheDocument()
    expect(screen.queryByText(/^最近读取/)).not.toBeInTheDocument()
    expect(realtime.subscribed()).not.toContain('/topic/dq-quarantine')
    expect(realtime.deliver('/topic/dq-quarantine/incident', { status: 'ALERT' })).toBe(false)

    const suspectReads = served.suspectReads.length
    act(() => {
      vi.advanceTimersByTime(120_000)
    })
    expect(served.workbenchReads).toHaveLength(1)
    expect(served.suspectReads).toHaveLength(suspectReads)

    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(served.workbenchReads).toHaveLength(2)
    })
    expect(screen.getByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    expect(screen.queryByText('质量隔离数据读取失败')).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await verdict()).toHaveTextContent('需要确认事件')
    expect(screen.getByText('最近窗口内暂无隔离事件。')).toBeInTheDocument()
    await waitFor(() => {
      expect(realtime.subscribed()).toContain('/topic/dq-quarantine')
    })
    expect(served.writes).toEqual([])
  })

  it('is refused when the autonomy check is refused, even while the workbench is merely failing [E-Q7-29]', async () => {
    serveDq({ workbench: [() => broken(504)], autonomy: [() => refused(403)] })
    await renderDq()
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    expect(screen.queryByText('质量隔离数据读取失败')).not.toBeInTheDocument()
  })
})

describe('dq page · suspects', () => {
  it('shows the suspect sources and narrows to one on a click, asking for it [E-Q7-10] [E-Q7-11]', async () => {
    const user = userEvent.setup()
    const served = serveDq()
    await renderDq('/dq-quarantine?tab=suspects&symbol=BTC-USDT')
    const sources = await screen.findByRole('list', { name: '可疑来源' })
    expect(sources).toHaveTextContent('Bybit2 次最大 5.60σ')
    expect(within(screen.getByRole('table', { name: '跨源可疑事件' })).getAllByRole('row')[1]).toHaveTextContent(
      '5.60σ',
    )
    await user.click(within(sources).getByRole('button', { name: /Bybit/ }))
    await waitFor(() => {
      expect(Object.fromEntries(served.suspectReads.at(-1) ?? [])).toEqual({
        recentHours: '24',
        limit: '120',
        minSigma: '3',
        symbol: 'BTC-USDT',
        source: 'Bybit',
      })
    })
    expect(
      within(screen.getByRole('list', { name: '可疑来源' })).getByRole('button', { name: /Bybit/ }),
    ).toHaveAttribute('aria-pressed', 'true')
  })

  it('a failure of the suspects stays in their tab; with a snapshot it keeps it [E-Q7-12] [E-Q7-18]', async () => {
    const user = userEvent.setup()
    serveDq({ suspects: [() => broken(503)] })
    await renderDq('/dq-quarantine?tab=suspects')
    expect(await screen.findByText('跨源可疑数据暂不可用（不影响隔离主数据）')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: '需要确认事件' })).toBeInTheDocument()

    server.use(http.get('/api/monitor/dq/suspect', () => ok(dataOf('dq/suspect.ok'))))
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await screen.findByRole('list', { name: '可疑来源' })).toBeInTheDocument()
    server.use(http.get('/api/monitor/dq/suspect', () => broken(503)))
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await screen.findByText(/可疑数据刷新失败，保留上次快照/)
    expect(screen.getByRole('list', { name: '可疑来源' })).toBeInTheDocument()
  })

  it('a refusal of the suspects hides only them and stops asking for them until rechecked [E-Q7-19] [E-Q7-20] [E-Q7-55]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const user = userEvent.setup()
    const served = serveDq({ role: 'ops', suspects: [() => refused(403), () => ok(dataOf('dq/suspect.ok'))] })
    await renderDq('/dq-quarantine?tab=suspects')
    expect(await screen.findByText('无权读取跨源可疑数据')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: '需要确认事件' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '人工接管' })).toBeInTheDocument()
    act(() => {
      vi.advanceTimersByTime(120_000)
    })
    await waitFor(() => {
      expect(served.workbenchReads.length).toBeGreaterThan(1)
    })
    expect(served.suspectReads).toHaveLength(1)
    await user.click(screen.getByRole('button', { name: '重新检查可疑数据权限' }))
    expect(await screen.findByRole('list', { name: '可疑来源' })).toBeInTheDocument()
  })

  it('a newer refusal is not undone by an older answer arriving late, and nothing read before the page was refused comes back [E-Q7-02] [E-Q7-03] [E-Q7-21] [E-Q7-22]', async () => {
    const user = userEvent.setup()
    const late = deferred()
    const served = serveDq({
      suspects: [
        () => ok(dataOf('dq/suspect.ok')),
        async () => {
          await late.promise
          return ok(dataOf('dq/suspect.ok'))
        },
        () => refused(403),
      ],
    })
    await renderDq()
    await rowsTable()
    // The suspects follow the pair: one pair is still being read when another is chosen and refused.
    await user.selectOptions(screen.getByRole('combobox', { name: '交易对' }), 'BTC-USDT')
    await waitFor(() => {
      expect(served.suspectReads).toHaveLength(2)
    })
    await user.selectOptions(screen.getByRole('combobox', { name: '交易对' }), 'ETH-USDT')
    await user.click(screen.getByRole('tab', { name: /跨源可疑/ }))
    expect(await screen.findByText('无权读取跨源可疑数据')).toBeInTheDocument()
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.getByText('无权读取跨源可疑数据')).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: '可疑来源' })).not.toBeInTheDocument()
  })

  it('shows no suspects read before the page was refused once it recovers [E-Q7-22]', async () => {
    const user = userEvent.setup()
    serveDq({
      workbench: [captured, () => refused(403), captured],
      suspects: [() => ok(dataOf('dq/suspect.ok')), () => broken(503)],
    })
    await renderDq('/dq-quarantine?tab=suspects')
    expect(await screen.findByRole('list', { name: '可疑来源' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await screen.findByText('跨源可疑数据暂不可用（不影响隔离主数据）')).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: '可疑来源' })).not.toBeInTheDocument()
  })
})

describe('dq page · operators', () => {
  it('offers the writes to operators only; a plain account is told why [E-Q7-52→M73]', async () => {
    serveDq({ role: 'user' })
    await renderDq()
    await verdict()
    expect(screen.getByText('人工接管与事件确认需要运维或管理员权限。')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '人工接管' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '确认事件' })).not.toBeInTheDocument()
  })

  it.each([
    { status: 200, dialogs: 0, successes: 1, message: '已确认当前事件', acknowledgement: '已确认ops-wang / no-ticket' },
    {
      status: 503,
      dialogs: 1,
      successes: 0,
      message: /确认事件结果待核对：.*请求可能已生效，请刷新核对后再操作/,
      acknowledgement: '待确认待人工确认',
    },
  ])(
    'acknowledges with truthful write outcome $status and requires fresh reads after the write [E-Q7-31] [E-Q7-32] [E-Q7-33]',
    async ({ status, dialogs, successes, message, acknowledgement }) => {
      // Clock ties must not let an earlier read confirm a later write.
      vi.useFakeTimers({ toFake: ['Date'] })
      const user = userEvent.setup()
      const reread = deferred()
      const served = serveDq({
        role: 'ops',
        writes: {
          ack: () =>
            status === 200
              ? respondWith('dq/acknowledge.ok')
              : HttpResponse.json({ code: 10004, message: 'synthetic private database detail' }, { status: 503 }),
        },
        workbench: [
          captured,
          async () => {
            await reread.promise
            return capturedWith('acknowledgement', 'dq/acknowledge.ok')()
          },
        ],
      })
      await renderDq()
      await verdict()
      await user.click(screen.getByRole('button', { name: '确认事件' }))
      const dialog = await screen.findByRole('dialog', { name: '确认事件' })
      expect(dialog).toHaveTextContent('操作人：analyst')
      await user.clear(within(dialog).getByRole('textbox', { name: /保持时长/ }))
      await user.type(within(dialog).getByRole('textbox', { name: /保持时长/ }), '300')
      await user.click(within(dialog).getByRole('button', { name: '确认事件' }))
      expect(within(dialog).getByText('保持时长须为 1–240 分钟的整数')).toBeInTheDocument()
      expect(within(dialog).getByText('请写明原因')).toBeInTheDocument()
      expect(served.writes).toEqual([])

      await user.clear(within(dialog).getByRole('textbox', { name: /保持时长/ }))
      await user.type(within(dialog).getByRole('textbox', { name: /保持时长/ }), '30')
      await user.type(within(dialog).getByRole('textbox', { name: /确认说明/ }), '已接手覆盖率问题')
      const readsBefore = served.workbenchReads.length
      await user.click(within(dialog).getByRole('button', { name: '确认事件' }))

      await waitFor(() => expect(screen.queryAllByRole('dialog', { name: '确认事件' })).toHaveLength(dialogs))
      await waitFor(() => expect(screen.getAllByText(message).length).toBeGreaterThanOrEqual(1))
      expect(screen.queryByText(/synthetic private database detail/)).not.toBeInTheDocument()
      expect(served.writes).toEqual([
        {
          path: '/api/monitor/dq/incident/ack',
          // The backend records the signed-in user as the operator (FR-29): none is sent.
          body: { note: '已接手覆盖率问题', ticketId: '', holdMs: 1_800_000 },
        },
      ])
      expect(screen.queryAllByText('已确认当前事件')).toHaveLength(successes)
      // A refusal keeps its dialog open; close it before inspecting the modal's inert background.
      await user.keyboard('{Escape}')
      await waitFor(() => expect(screen.queryByRole('dialog', { name: '确认事件' })).not.toBeInTheDocument())
      // The answer is shown before the page is read again.
      expect(cell('事件确认')).toHaveTextContent(acknowledgement)
      await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('操作后状态待核对，旧执行结果不代表本次操作'))
      expect(cell('采集执行闭环')).not.toHaveTextContent('采集器已执行')
      await waitFor(() => {
        expect(served.workbenchReads).toHaveLength(readsBefore + 1)
      })
      await act(async () => {
        reread.release()
        await reread.promise
      })
      await waitFor(() => expect(cell('事件确认')).toHaveTextContent('已确认ops-wang / no-ticket'))
      expect(served.workbenchReads).toHaveLength(readsBefore + 1)
      await waitFor(() => expect(cell('采集执行闭环')).toHaveTextContent('采集器已执行'))
      expect(served.writes).toHaveLength(1)
    },
  )

  it('pauses an exchange only after the effect is shown and the word is typed [E-Q7-36]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    const served = serveDq({
      role: 'ops',
      workbench: [captured, capturedWith('manualOverride', 'dq/override.ok')],
      writes: {
        manual: async () => {
          await slow.promise
          return respondWith('dq/override.ok')
        },
      },
    })
    await renderDq()
    await verdict()
    await user.click(screen.getByRole('button', { name: '人工接管' }))
    const dialog = await screen.findByRole('dialog', { name: '人工接管' })
    await user.type(within(dialog).getByRole('textbox', { name: /抑制交易对/ }), '???')
    await user.click(within(dialog).getByRole('button', { name: '下一步：查看影响' }))
    expect(within(dialog).getByText('无法识别：???')).toBeInTheDocument()
    await user.click(within(dialog).getByRole('radio', { name: /整所暂停/ }))
    expect(within(dialog).queryByRole('textbox', { name: /抑制交易对/ })).not.toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: '下一步：查看影响' }))
    expect(within(dialog).getByText('整所暂停须选择交易所')).toBeInTheDocument()
    expect(within(dialog).getByText('请填写工单号')).toBeInTheDocument()
    await user.selectOptions(within(dialog).getByRole('combobox', { name: '交易所' }), 'okx')
    await user.type(within(dialog).getByRole('textbox', { name: /原因/ }), 'okx feed corrupt')
    await user.type(within(dialog).getByRole('textbox', { name: /工单号/ }), 'INC-50')
    await user.click(within(dialog).getByRole('button', { name: '下一步：查看影响' }))

    const confirm = await screen.findByRole('dialog', { name: '确认人工接管' })
    expect(confirm).toHaveTextContent('将对 OKX 执行「整所暂停」，持续 60 分钟')
    expect(confirm).toHaveTextContent('采集器将停止采集 OKX 的全部交易对，并降低各交易所的采集负载。')
    const go = within(confirm).getByRole('button', { name: '确认接管' })
    expect(go).toBeDisabled()
    await user.type(within(confirm).getByRole('textbox'), '暂停')
    await user.dblClick(go)
    expect(within(confirm).getByRole('button', { name: '正在接管…' })).toBeDisabled()
    await act(async () => {
      slow.release()
      await slow.promise
    })
    await waitFor(() => {
      expect(cell('人工接管')).toHaveTextContent('暂停并降载OKX / ops-wang')
    })
    expect(served.writes).toHaveLength(1)
    expect(served.writes[0]?.body).toEqual({
      note: 'okx feed corrupt',
      ticketId: 'INC-50',
      exchange: 'OKX',
      suppressedSymbols: [],
      forceLoadShedding: true,
      pauseExchange: true,
      holdMs: 3_600_000,
    })
  })

  it('releases only a takeover in force, with a reason', async () => {
    const user = userEvent.setup()
    const served = serveDq({
      role: 'ops',
      workbench: [
        () =>
          ok(
            dataOf('dq/quarantine.captured', (data) => ({
              ...data,
              manualOverride: {
                ...(isJson(data['manualOverride']) ? data['manualOverride'] : {}),
                active: true,
                action: 'SUPPRESS_SYMBOLS',
                exchange: 'BINANCE',
              },
            })),
          ),
      ],
    })
    await renderDq()
    await verdict()
    await user.click(screen.getByRole('button', { name: '释放接管' }))
    const dialog = await screen.findByRole('dialog', { name: '释放人工接管' })
    expect(dialog).toHaveTextContent('当前接管：抑制交易对 · Binance')
    await user.type(within(dialog).getByRole('textbox', { name: /原因/ }), 'feed recovered')
    await user.click(within(dialog).getByRole('button', { name: '确认释放' }))
    await waitFor(() => {
      expect(served.writes).toHaveLength(1)
    })
    expect(served.writes[0]).toEqual({
      path: '/api/monitor/dq/remediation/manual/release',
      body: { note: 'feed recovered', ticketId: '' },
    })
    expect(await screen.findByText('已释放人工接管')).toBeInTheDocument()
  })

  it('says a refused write is not allowed, without refusing the page', async () => {
    const user = userEvent.setup()
    serveDq({ role: 'ops', writes: { ack: () => refused(403) } })
    await renderDq()
    await verdict()
    await user.click(screen.getByRole('button', { name: '确认事件' }))
    const dialog = await screen.findByRole('dialog', { name: '确认事件' })
    await user.type(within(dialog).getByRole('textbox', { name: /确认说明/ }), '已接手')
    await user.click(within(dialog).getByRole('button', { name: '确认事件' }))
    expect(await within(dialog).findByText('确认事件失败：当前账号无权执行此操作')).toBeInTheDocument()
    expect(screen.queryByText('当前账号无权查看质量隔离数据')).not.toBeInTheDocument()
  })

  it('does not trust a write that finished after the page was refused, even once it recovered [E-Q7-34]', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const user = userEvent.setup()
    const slow = deferred()
    const served = serveDq({
      role: 'ops',
      workbench: [captured, () => refused(403), captured],
      writes: {
        ack: async () => {
          await slow.promise
          return respondWith('dq/acknowledge.ok')
        },
      },
    })
    await renderDq()
    await verdict()
    await user.click(screen.getByRole('button', { name: '确认事件' }))
    const dialog = await screen.findByRole('dialog', { name: '确认事件' })
    await user.type(within(dialog).getByRole('textbox', { name: /确认说明/ }), '已接手')
    await user.click(within(dialog).getByRole('button', { name: '确认事件' }))
    await waitFor(() => {
      expect(served.writes).toHaveLength(1)
    })
    // The next timed read is refused while the write is still under way.
    act(() => {
      vi.advanceTimersByTime(60_000)
    })
    expect(await screen.findByText('当前账号无权查看质量隔离数据')).toBeInTheDocument()
    const recheck = screen.getByRole('button', { name: '重新检查权限' })
    await waitFor(() => {
      expect(recheck).toBeEnabled()
    })
    await user.click(recheck)
    await verdict()
    await act(async () => {
      slow.release()
      await slow.promise
    })
    expect(screen.queryByText('已确认当前事件')).not.toBeInTheDocument()
    expect(cell('事件确认')).toHaveTextContent('待确认')
  })

  it('leaves nothing behind when the page is left with a read and a write under way [E-Q7-35] [E-Q7-37] [E-Q7-47]', async () => {
    const user = userEvent.setup()
    const slow = deferred()
    const served = serveDq({
      role: 'ops',
      writes: {
        ack: async () => {
          await slow.promise
          return respondWith('dq/acknowledge.ok')
        },
      },
    })
    // The settings page an operator lands on reads the operator consoles.
    server.use(http.get('/api/admin/system/consoles', () => respondWith('admin/consoles.ok')))
    const { router, realtime } = await renderDq()
    await verdict()
    await act(async () => {
      realtime.connect()
      await Promise.resolve()
    })
    await user.click(screen.getByRole('button', { name: '确认事件' }))
    const dialog = await screen.findByRole('dialog', { name: '确认事件' })
    await user.type(within(dialog).getByRole('textbox', { name: /确认说明/ }), '已接手')
    await user.click(within(dialog).getByRole('button', { name: '确认事件' }))
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    expect(realtime.subscribed()).not.toContain('/topic/dq-quarantine')
    const reads = served.workbenchReads.length
    await act(async () => {
      slow.release()
      await slow.promise
    })
    expect(screen.queryByText('已确认当前事件')).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: '质量隔离台' })).not.toBeInTheDocument()
    expect(served.writes).toHaveLength(1)
    expect(served.workbenchReads.length).toBeLessThanOrEqual(reads + 1)
  })
})
