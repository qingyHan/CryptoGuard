import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'

import { sample, type SampleName } from '@test/fixtures/samples'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

/**
 * A stand-in for Lightweight Charts, which needs a canvas jsdom does not have: it records the lines each
 * chart was given, so the thresholds drawn can be checked. The real drawing is checked end to end.
 */
const drawn = vi.hoisted(() => {
  const lines: { kind: string; data: unknown[] }[] = []
  /** A series definition: adding it records a new line. */
  const series = (kind: string) => () => {
    const entry = { kind, data: [] as unknown[] }
    lines.push(entry)
    return {
      setData: (data: unknown[]) => {
        entry.data = data
      },
      update: () => undefined,
      applyOptions: () => undefined,
      createPriceLine: () => ({}),
      removePriceLine: () => undefined,
    }
  }
  return { lines, series }
})

vi.mock('lightweight-charts', () => {
  const kinds: Record<string, () => unknown> = { Line: drawn.series('line'), Area: drawn.series('area') }
  return {
    LineSeries: 'Line',
    AreaSeries: 'Area',
    CandlestickSeries: 'Candlestick',
    HistogramSeries: 'Histogram',
    LineStyle: { Dashed: 2 },
    ColorType: { Solid: 'solid' },
    CrosshairMode: { Magnet: 1 },
    createSeriesMarkers: () => ({ setMarkers: () => undefined }),
    createChart: () => ({
      addSeries: (definition: string) => kinds[definition]?.(),
      removeSeries: () => undefined,
      priceScale: () => ({ applyOptions: () => undefined }),
      timeScale: () => ({ fitContent: () => undefined }),
      applyOptions: () => undefined,
      remove: () => undefined,
    }),
  }
})

beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/pages/storage'),
    import('@/pages/storage/StorageDialogs'),
    import('@/shared/charts/chart-model'),
  ])
}, 30_000)

afterEach(() => {
  vi.useRealTimers()
  drawn.lines.length = 0
})

type Answer = () => Response | Promise<Response>
type Json = Record<string, unknown>

const refused = (status: 401 | 403 = 403): Response =>
  HttpResponse.json({ code: status, message: 'Access Denied', success: false }, { status })
const broken = (status = 500): Response =>
  HttpResponse.json({ code: status, message: '服务器内部错误', success: false }, { status })
const offline = (): Response => HttpResponse.error()
const answer =
  (name: SampleName): Answer =>
  () =>
    respondWith(name)
const ok = (data: unknown): Response => HttpResponse.json({ code: 200, message: 'Success', data, success: true })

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

function dataOf(name: SampleName): Json {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  const { data } = body
  if (typeof data !== 'object' || data === null || Array.isArray(data)) throw new TypeError(`${name} is not an object.`)
  return { ...data }
}

/** The captured overview with its risk, and any other field, changed. */
function overviewWith(risk: Json, fields: Json = {}): Answer {
  const data = dataOf('storage/overview.captured')
  const captured = data['storageRisk']
  return () => ok({ ...data, ...fields, storageRisk: { ...(typeof captured === 'object' ? captured : {}), ...risk } })
}

const trendOf =
  (rows: readonly Json[]): Answer =>
  () =>
    ok(rows)

interface Options {
  role?: 'admin' | 'ops' | 'user'
  overview?: Answer[]
  trend?: Answer[]
  policies?: Answer[]
  run?: Answer[]
  job?: Answer[]
  save?: Answer[]
}

/** Answers the page's reads and writes in turn and records what was asked. */
function serveStorage(options: Options = {}) {
  const calls = {
    trend: [] as string[],
    runs: [] as unknown[],
    jobs: [] as string[],
    saves: [] as { id: string; body: unknown }[],
    reads: 0,
  }
  const counts = new Map<string, number>()
  const next = (name: string, answers: readonly Answer[] | undefined, fallback: Answer): Answer => {
    const count = (counts.get(name) ?? 0) + 1
    counts.set(name, count)
    return answers === undefined ? fallback : pick(answers, count)
  }
  const refresh: Record<NonNullable<Options['role']>, SampleName> = {
    admin: 'auth/refresh.admin',
    ops: 'auth/refresh.ops',
    user: 'auth/refresh.ok',
  }
  server.use(
    http.post('/api/auth/refresh', () => respondWith(refresh[options.role ?? 'ops'])),
    http.get('/api/admin/storage/overview', () => {
      calls.reads += 1
      return next('overview', options.overview, answer('storage/overview.captured'))()
    }),
    http.get('/api/admin/storage/usage/trend', ({ request }) => {
      calls.trend.push(new URL(request.url).search)
      return next('trend', options.trend, answer('storage/trend.captured'))()
    }),
    http.get('/api/admin/lifecycle/policies', () =>
      next('policies', options.policies, answer('storage/policies.captured'))(),
    ),
    http.post('/api/admin/lifecycle/jobs/run', async ({ request }) => {
      calls.runs.push(await request.json())
      return next('run', options.run, answer('storage/run.ok'))()
    }),
    http.get('/api/admin/lifecycle/jobs/:jobId', ({ params }) => {
      calls.jobs.push(String(params['jobId']))
      return next('job', options.job, answer('storage/run.ok'))()
    }),
    http.put('/api/admin/lifecycle/policies/:policyId', async ({ request, params }) => {
      calls.saves.push({ id: String(params['policyId']), body: await request.json() })
      return next('save', options.save, answer('storage/policy-saved.ok'))()
    }),
  )
  return calls
}

async function renderStorage(path = '/storage-governance') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '存储治理', level: 1 })
  return rendered
}

const capacity = (): Promise<HTMLElement> => screen.findByRole('region', { name: '容量与风险' })
/** The page's own 「执行清理」 (the dialog's has the same name, and hides the page while open). */
const cleanupButton = (): HTMLElement => screen.getByRole('button', { name: '执行清理' })
const dialog = (name: string): Promise<HTMLElement> => screen.findByRole('dialog', { name })

/** Opens the clean-up and runs the dry run; the answer is the run's. */
async function startCleanup(user: ReturnType<typeof userEvent.setup>): Promise<HTMLElement> {
  await capacity()
  await user.click(cleanupButton())
  const flow = await dialog('保留期清理')
  await user.click(within(flow).getByRole('button', { name: '开始演练' }))
  return flow
}

describe('storage page · reading', () => {
  it('a tenant administrator can read but cannot change global policies or run clean-up', async () => {
    const calls = serveStorage({ role: 'admin' })
    await renderStorage()
    expect(await screen.findByRole('region', { name: '容量与风险' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '执行清理' })).toBeDisabled()
    expect(screen.queryAllByRole('button', { name: /编辑/ })).toHaveLength(0)
    expect(screen.getByText(/修改全局保留策略和执行清理需要运维权限/)).toBeInTheDocument()
    expect(calls.saves).toEqual([])
    expect(calls.runs).toEqual([])
  })

  it('leads with the volume risk and its trend, then the stores, policies and latest run [E-G7-12→M76] [E-G7-14] [E-G7-17]', async () => {
    const calls = serveStorage()
    await renderStorage()
    const main = await capacity()
    expect(within(main).getByText('存储风险处于健康区间')).toBeInTheDocument()
    expect(within(main).getByText('正常')).toBeInTheDocument()
    expect(within(main).getByText('数据卷磁盘占用')).toBeInTheDocument()
    expect(within(main).getByText('101 GB / 1007 GB')).toBeInTheDocument()
    expect(await within(main).findByRole('figure', { name: '数据卷用量趋势' })).toBeInTheDocument()
    expect(within(main).queryByText(/数据采集中/)).not.toBeInTheDocument()
    expect(within(main).getByRole('list', { name: '趋势说明' })).toHaveTextContent('预警阈值 705 GB高危阈值 856 GB')
    // The volume, then both thresholds as flat lines across the samples.
    await waitFor(() => {
      expect(drawn.lines.slice(0, 3).map((line) => [line.kind, line.data.length])).toEqual([
        ['area', 121],
        ['line', 2],
        ['line', 2],
      ])
    })
    expect(calls.trend).toEqual(['?days=7'])
    const stores = screen.getByRole('region', { name: '库表用量' })
    // The figure, and the latest point of its own trend.
    expect(within(stores).getAllByText('10.55 MB')).toHaveLength(2)
    expect(within(stores).getAllByText('未采集')).toHaveLength(2)
    expect(within(stores).getByRole('list', { name: '分层用量趋势' })).toBeInTheDocument()
    expect(screen.getByRole('table', { name: 'ClickHouse 保留策略' })).toBeInTheDocument()
    expect(screen.getByText('还没有执行过清理作业。')).toBeInTheDocument()
    await waitFor(() => {
      expect(main.closest('[aria-busy]')).toHaveAttribute('aria-busy', 'false')
    })
    expect(document.querySelector('[data-state]')).toBeNull()
  })

  it('an all-zero overview is still a reading, not an error', async () => {
    serveStorage({
      overview: [
        overviewWith(
          { level: 'HEALTHY', volumeUsedBytes: 0, volumeTotalBytes: 1024, volumeUsageRate: 0 },
          { mysqlBytes: 0, clickhouseBytes: 0, dockerWslBytes: 0 },
        ),
      ],
    })
    await renderStorage()
    const stores = await screen.findByRole('region', { name: '库表用量' })
    expect(within(stores).getAllByText('0 B')).toHaveLength(2)
    const main = await capacity()
    expect(within(main).getByText('0 B / 1.00 KB')).toBeInTheDocument()
    expect(within(main).getByText('0.00%')).toBeInTheDocument()
    expect(screen.queryByText('存储治理数据读取失败')).not.toBeInTheDocument()
  })

  it('an unreadable volume is unknown, with its reason and nothing measured [E-G7-13]', async () => {
    serveStorage({
      overview: [
        overviewWith({
          level: 'UNKNOWN',
          reason: 'data-volume-path-missing',
          auditReportStatus: 'UNAVAILABLE',
          volumeUsedBytes: 0,
          volumeTotalBytes: 0,
          volumeUsageRate: 0,
        }),
      ],
    })
    await renderStorage()
    const main = await capacity()
    expect(within(main).getByText('存储风险状态未知')).toBeInTheDocument()
    expect(within(main).getByText('未知')).toBeInTheDocument()
    expect(within(main).getByText('UNAVAILABLE')).toBeInTheDocument()
    expect(within(main).getByText(/配置的数据卷路径不存在/)).toBeInTheDocument()
    expect(within(main).getAllByText('未采集').length).toBeGreaterThan(0)
  })

  it('shows measured bytes without a rate, percentage thresholds or exhaustion estimate after a partial audit', async () => {
    serveStorage({
      overview: [
        () =>
          ok({
            ...dataOf('storage/overview.captured'),
            dockerWslBytes: 900,
            storageRisk: {
              enabled: true,
              level: 'UNKNOWN',
              reason: 'data-volume-usage-incomplete',
              auditReportStatus: 'READY',
              volumeUsedBytes: 900,
              warnRate: 0.7,
              criticalRate: 0.85,
            },
          }),
      ],
    })
    await renderStorage()
    const main = await capacity()
    expect(within(main).getByText('存储风险状态未知')).toBeInTheDocument()
    expect(within(main).getByText('已采集部分数据卷读数，当前信息不足以判断存储风险。')).toBeInTheDocument()
    expect(within(main).getByText('900 B')).toBeInTheDocument()
    expect(within(main).getByText('未采集')).toBeInTheDocument()
    const trend = await within(main).findByRole('figure', { name: '数据卷用量趋势' })
    expect(trend).not.toHaveTextContent('预警阈值')
    expect(within(main).getByRole('list', { name: '趋势说明' })).toHaveTextContent('无法估计写满时间')
  })

  it('a critical volume shows its usage, both thresholds and the byte budgets in use [E-G7-15]', async () => {
    serveStorage({
      overview: [
        overviewWith({
          level: 'CRITICAL',
          reason: 'data-volume-over-critical-threshold',
          auditReportStatus: 'READY',
          volumeUsageRate: 0.95,
          warnRate: 0.7,
          criticalRate: 0.85,
          criticalBytes: 900 * 1024 ** 3,
        }),
      ],
    })
    await renderStorage()
    const main = await capacity()
    expect(within(main).getByText('存储风险已达临界阈值')).toBeInTheDocument()
    expect(within(main).getByText('高危')).toBeInTheDocument()
    expect(within(main).getByText('READY')).toBeInTheDocument()
    expect(within(main).getByText('95.00%')).toBeInTheDocument()
    expect(within(main).getByText('70.00% / 85.00%')).toBeInTheDocument()
    expect(within(main).getByText(/另启用绝对占用预算：预警 未启用 \/ 高危 900 GB/)).toBeInTheDocument()
  })

  it('risk monitoring switched off says so, not healthy', async () => {
    serveStorage({ overview: [overviewWith({ enabled: false, level: 'HEALTHY' })] })
    await renderStorage()
    const main = await capacity()
    expect(within(main).getByText('风险监测已关闭')).toBeInTheDocument()
    expect(within(main).getByText('未监测')).toBeInTheDocument()
    expect(within(main).queryByText('存储风险处于健康区间')).not.toBeInTheDocument()
  })

  it('draws a trend from two samples up, says it is still collecting below that, in time order [E-G7-18] [E-G7-19→M76]', async () => {
    const user = userEvent.setup()
    const calls = serveStorage({
      trend: [
        trendOf([{ ts: '2026-10-27T08:00:00', dockerWslBytes: 100 }]),
        trendOf([
          { ts: '2026-10-27T08:10:00', dockerWslBytes: 300, mysqlBytes: 3 },
          { ts: '2026-10-27T08:00:00', dockerWslBytes: 200, mysqlBytes: 2 },
        ]),
      ],
    })
    await renderStorage()
    const main = await capacity()
    expect(
      await within(main).findByText('数据采集中……趋势按 5 分钟采样持久化，运行一段时间后回看本图。'),
    ).toBeInTheDocument()
    expect(within(main).queryByRole('figure')).not.toBeInTheDocument()
    await user.click(within(main).getByRole('radio', { name: '30 天' }))
    expect(calls.trend).toEqual(['?days=7', '?days=30'])
    const figure = await within(main).findByRole('figure', { name: '数据卷用量趋势' })
    expect(figure).toHaveTextContent('共 2 个样本，最新 300 B')
    expect(within(main).getByText(/样本跨度不足 24 小时/)).toBeInTheDocument()
  })

  it('says how far back the trend goes when the backend returns its most samples', async () => {
    const start = Date.parse('2026-10-01T00:00:00Z')
    const rows = Array.from({ length: 3000 }, (_, index) => ({
      ts: new Date(start + index * 300_000).toISOString(),
      dockerWslBytes: 100 * 1024 ** 3 + index * 1024 ** 2,
    }))
    serveStorage({ trend: [trendOf(rows)] })
    await renderStorage()
    const main = await capacity()
    expect(await within(main).findByText(/后端每次最多返回 3000 个样本/)).toBeInTheDocument()
    expect(within(main).getByText(/预计 .* 前后写满数据卷/)).toBeInTheDocument()
  })
})

describe('storage page · failures', () => {
  it('names what failed and keeps the rest; one read failing is never a full success [E-G7-11→M76] [E-G7-20→M76]', async () => {
    const user = userEvent.setup()
    serveStorage({ trend: [() => broken(), () => broken(), answer('storage/trend.captured')] })
    await renderStorage()
    const banner = await screen.findByText('部分数据读取失败')
    expect(screen.getByText(/用量趋势读取失败，已保留其余可用数据/)).toBeInTheDocument()
    expect(within(await capacity()).getByText('用量趋势暂不可用')).toBeInTheDocument()
    expect(screen.getByRole('table', { name: 'ClickHouse 保留策略' })).toBeInTheDocument()
    await user.click(within(banner.closest('div') ?? document.body).getByRole('button', { name: '重试' }))
    await waitFor(() => {
      expect(screen.getAllByText(/用量趋势读取失败/)).toHaveLength(1)
    })
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await waitFor(() => {
      expect(screen.queryByText('部分数据读取失败')).not.toBeInTheDocument()
    })
  })

  it('everything failing is one error that can be retried, and a retry that reads all is the page again [E-G7-09→M76] [E-G7-10→M76]', async () => {
    const user = userEvent.setup()
    serveStorage({
      overview: [() => broken(), answer('storage/overview.captured')],
      trend: [() => broken(), answer('storage/trend.captured')],
      policies: [() => offline(), answer('storage/policies.captured')],
    })
    await renderStorage()
    expect(await screen.findByText('存储治理数据读取失败')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '容量与风险' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await capacity()).toBeInTheDocument()
    expect(screen.queryByText('部分数据读取失败')).not.toBeInTheDocument()
    expect(screen.queryByText('存储治理数据读取失败')).not.toBeInTheDocument()
  })

  it('a later read answering first wins over an older one that comes late [E-G7-16]', async () => {
    const user = userEvent.setup()
    const late = deferred()
    serveStorage({
      overview: [
        answer('storage/overview.captured'),
        async () => {
          await late.promise
          return overviewWith({ level: 'CRITICAL' }, { latestJob: {} })()
        },
        overviewWith({ level: 'HEALTHY' }, { latestJob: { jobId: 'LCJ-9', status: 'SUCCESS' } }),
      ],
    })
    await renderStorage()
    await capacity()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    // A saved policy reads the page again while the refresh is still out.
    await user.click(screen.getByRole('button', { name: '编辑 CLICKHOUSE_ADS_ARBITRAGE_ALERTS' }))
    const editor = await dialog('编辑保留策略')
    await user.click(within(editor).getByRole('button', { name: '保存' }))
    expect(await screen.findByText('LCJ-9')).toBeInTheDocument()
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.getByText('LCJ-9')).toBeInTheDocument()
    expect(within(await capacity()).getByText('存储风险处于健康区间')).toBeInTheDocument()
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '刷新' })).toBeEnabled()
    })
  })
})

describe('storage page · refusal', () => {
  it('any read refused hides the page and disables the clean-up; only a refresh reading all lifts it [E-G7-05] [E-G7-07] [E-G7-08] [E-G7-30]', async () => {
    const user = userEvent.setup()
    const calls = serveStorage({
      trend: [() => refused(401), () => refused(401), answer('storage/trend.captured')],
      policies: [answer('storage/policies.captured'), () => broken(), answer('storage/policies.captured')],
    })
    await renderStorage()
    expect(await screen.findByText('当前账号无权查看存储治理数据')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '容量与风险' })).not.toBeInTheDocument()
    expect(screen.queryByRole('table')).not.toBeInTheDocument()
    expect(cleanupButton()).toBeDisabled()
    // Still refused, and policies failing does not lift it.
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
    })
    expect(screen.getByText('当前账号无权查看存储治理数据')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await capacity()).toBeInTheDocument()
    expect(cleanupButton()).toBeEnabled()
    expect(calls.runs).toEqual([])
  })

  it('reads that succeeded alongside the refusal do not count towards lifting it', async () => {
    const user = userEvent.setup()
    serveStorage({
      trend: [() => refused(), answer('storage/trend.captured')],
      overview: [answer('storage/overview.captured'), () => broken(), answer('storage/overview.captured')],
    })
    await renderStorage()
    await user.click(await screen.findByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
    })
    // The trend reads now but the overview failed: the first round's overview proves nothing.
    expect(screen.getByText('当前账号无权查看存储治理数据')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await capacity()).toBeInTheDocument()
  })

  it('a check that fails on the network keeps the refusal and can be tried again [E-G7-01]', async () => {
    const user = userEvent.setup()
    serveStorage({ overview: [() => refused(), () => offline()] })
    await renderStorage()
    await user.click(await screen.findByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
    })
    expect(screen.getByText('当前账号无权查看存储治理数据')).toBeInTheDocument()
    expect(screen.queryByText('存储治理数据读取失败')).not.toBeInTheDocument()
  })

  it('a refusal closes an open policy editor, and it opens fresh afterwards [E-G7-06]', async () => {
    const user = userEvent.setup()
    const { queryClient } = await (async () => {
      serveStorage({
        overview: [answer('storage/overview.captured'), () => refused(), answer('storage/overview.captured')],
      })
      return renderStorage()
    })()
    await capacity()
    await user.click(screen.getByRole('button', { name: '编辑 CLICKHOUSE_DWD_TRADE_NORM' }))
    const editor = await dialog('编辑保留策略')
    await user.clear(within(editor).getByRole('textbox', { name: /保留天数/ }))
    await user.type(within(editor).getByRole('textbox', { name: /保留天数/ }), '7')
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: ['storage'] })
    })
    expect(await screen.findByText('当前账号无权查看存储治理数据')).toBeInTheDocument()
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '编辑保留策略' })).not.toBeInTheDocument()
    })
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await capacity()
    await user.click(screen.getByRole('button', { name: '编辑 CLICKHOUSE_DWD_TRADE_NORM' }))
    expect(within(await dialog('编辑保留策略')).getByRole('textbox', { name: /保留天数/ })).toHaveValue('60')
  })

  it('a refusal arriving between the dry run and the run ends the clean-up: nothing more is sent [E-G7-02]', async () => {
    const user = userEvent.setup()
    const calls = serveStorage({
      run: [answer('storage/preview.ok')],
      // The dry run reads the page again, and that read is refused.
      overview: [answer('storage/overview.captured'), () => refused()],
    })
    await renderStorage()
    await startCleanup(user)
    expect(await screen.findByText('当前账号无权查看存储治理数据')).toBeInTheDocument()
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '保留期清理' })).not.toBeInTheDocument()
    })
    expect(calls.runs).toEqual([{ jobType: 'RETENTION_CYCLE', force: true, dryRun: true }])
  })

  it('leaving the page with the clean-up open sends nothing [E-G7-03]', async () => {
    const user = userEvent.setup()
    const calls = serveStorage({ run: [answer('storage/preview.ok')] })
    const { router } = await renderStorage()
    const flow = await startCleanup(user)
    await user.click(await within(flow).findByRole('button', { name: '下一步' }))
    await user.type(within(flow).getByRole('textbox', { name: '请输入「清理」以确认' }), '清理')
    await act(async () => {
      router.history.push('/somewhere-else')
      await router.load()
    })
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '保留期清理' })).not.toBeInTheDocument()
    })
    expect(calls.runs).toHaveLength(1)
  })

  it('sends a plain account to the overview and lists the page for operators [E-G7-29]', async () => {
    serveStorage({ role: 'user' })
    const { router } = await renderRoute({ history: ['/storage-governance'] })
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/dashboard')
    })
    expect(screen.queryByRole('link', { name: '存储治理' })).not.toBeInTheDocument()
  })

  it('opens for an operator', async () => {
    serveStorage({ role: 'ops' })
    await renderStorage()
    expect(await capacity()).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '存储治理' })).toBeInTheDocument()
  })
})

describe('storage page · clean-up', () => {
  it('runs in three steps: the scope, a dry run, then the run behind the word 清理; a second press sends nothing [E-G7-04]', async () => {
    const user = userEvent.setup()
    const calls = serveStorage({ run: [answer('storage/preview.ok'), answer('storage/run.ok')] })
    await renderStorage()
    await capacity()
    await user.click(cleanupButton())
    const flow = await dialog('保留期清理')
    expect(within(flow).getByText(/全部已启用的策略/)).toBeInTheDocument()
    const scope = within(flow).getByRole('list', { name: '将执行的策略' })
    expect(
      within(scope)
        .getAllByRole('listitem')
        .map((item) => item.firstChild?.textContent),
    ).toEqual([
      'ClickHouse · 16 个层 · 保留 30–730 天',
      expect.stringMatching(/^Lakehouse · 3 个层/),
      expect.stringMatching(/^MySQL · 3 个层/),
    ])
    expect(scope).toHaveTextContent('CLICKHOUSE_DWD_TRADE_NORM')
    await user.click(within(flow).getByRole('button', { name: '开始演练' }))
    expect(await within(flow).findByText('演练完成，未删除任何数据。')).toBeInTheDocument()
    expect(within(flow).getByText(/暂不返回预计删除的行数/)).toBeInTheDocument()
    await user.click(within(flow).getByRole('button', { name: '下一步' }))
    expect(flow).toHaveTextContent('将按 22 个层执行清理，最短保留 30 天，删除早于各层保留天数的数据。此操作不可撤销。')
    const run = within(flow).getByRole('button', { name: '执行清理' })
    expect(run).toBeDisabled()
    await user.type(within(flow).getByRole('textbox', { name: '请输入「清理」以确认' }), '清理')
    expect(run).toBeEnabled()
    await user.dblClick(run)
    expect(await within(flow).findByText('清理请求已执行，数据库空间由后台回收。')).toBeInTheDocument()
    expect(calls.runs).toEqual([
      { jobType: 'RETENTION_CYCLE', force: true, dryRun: true },
      { jobType: 'RETENTION_CYCLE', force: true, dryRun: false },
    ])
    await user.click(within(flow).getByRole('button', { name: '完成' }))
    const job = screen.getByRole('region', { name: '最新作业' })
    expect(within(job).getByText('成功')).toBeInTheDocument()
    expect(within(job).getByText('保留期清理')).toBeInTheDocument()
    expect(within(job).getByText('1.00 MB')).toBeInTheDocument()
  })

  it('a dry run that fails stops there, with its errors [E-G7-21→M76]', async () => {
    const user = userEvent.setup()
    const failed = dataOf('storage/run.failed')
    const calls = serveStorage({ run: [() => ok({ ...failed, jobType: 'RETENTION_PREVIEW' })] })
    await renderStorage()
    const flow = await startCleanup(user)
    expect(
      await within(flow).findByText('CLICKHOUSE_DWD_TRADE_NORM: DataAccessResourceFailureException'),
    ).toBeInTheDocument()
    expect(within(flow).getByRole('button', { name: '下一步' })).toBeDisabled()
    expect(within(flow).queryByText(/演练完成/)).not.toBeInTheDocument()
    expect(calls.runs).toHaveLength(1)
  })

  it('a run that fails is never told as done; the latest run shows its errors [E-G7-21→M76]', async () => {
    const user = userEvent.setup()
    serveStorage({ run: [answer('storage/preview.ok'), answer('storage/run.failed')] })
    await renderStorage()
    const flow = await startCleanup(user)
    await user.click(await within(flow).findByRole('button', { name: '下一步' }))
    await user.type(within(flow).getByRole('textbox', { name: '请输入「清理」以确认' }), '清理')
    await user.click(within(flow).getByRole('button', { name: '执行清理' }))
    expect(
      await within(flow).findByText('CLICKHOUSE_DWD_TRADE_NORM: DataAccessResourceFailureException'),
    ).toBeInTheDocument()
    expect(within(flow).queryByText(/清理请求已执行/)).not.toBeInTheDocument()
    await user.click(within(flow).getByRole('button', { name: '完成' }))
    const job = screen.getByRole('region', { name: '最新作业' })
    expect(within(job).getByText('失败')).toBeInTheDocument()
    expect(within(job).getByText('CLICKHOUSE_DWD_TRADE_NORM: DataAccessResourceFailureException')).toBeInTheDocument()
  })

  it('a refused or failed request says why in the dialog, and can be tried again', async () => {
    const user = userEvent.setup()
    serveStorage({ run: [() => broken(), answer('storage/preview.ok')] })
    await renderStorage()
    const flow = await startCleanup(user)
    expect(await within(flow).findByText(/演练失败：/)).toBeInTheDocument()
    await user.click(within(flow).getByRole('button', { name: '开始演练' }))
    expect(await within(flow).findByText('演练完成，未删除任何数据。')).toBeInTheDocument()
  })

  it('follows a run still under way until it is over, then reads the page again; no second run meanwhile', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) })
    const calls = serveStorage({
      run: [answer('storage/preview.ok'), answer('storage/run.running')],
      job: [answer('storage/run.running'), answer('storage/run.ok')],
    })
    await renderStorage()
    const flow = await startCleanup(user)
    await user.click(await within(flow).findByRole('button', { name: '下一步' }))
    await user.type(within(flow).getByRole('textbox', { name: '请输入「清理」以确认' }), '清理')
    await user.click(within(flow).getByRole('button', { name: '执行清理' }))
    expect(await within(flow).findByText(/清理进行中，每 3 秒查询一次作业状态/)).toBeInTheDocument()
    await user.click(within(flow).getByRole('button', { name: '在后台继续' }))
    expect(cleanupButton()).toBeDisabled()
    const before = calls.reads
    await act(async () => {
      await vi.advanceTimersByTimeAsync(6_500)
    })
    await waitFor(() => {
      expect(within(screen.getByRole('region', { name: '最新作业' })).getByText('成功')).toBeInTheDocument()
    })
    expect(calls.jobs.every((id) => id === 'LCJ-20261101080100-e5f6a7b8')).toBe(true)
    expect(calls.jobs.length).toBeGreaterThanOrEqual(2)
    await waitFor(() => {
      expect(calls.reads).toBeGreaterThan(before)
    })
    expect(cleanupButton()).toBeEnabled()
    expect(calls.runs).toHaveLength(2)
  })

  it('stops asking about a run once asking is refused, and says why', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) })
    const calls = serveStorage({
      run: [answer('storage/preview.ok'), answer('storage/run.running')],
      job: [() => refused()],
    })
    await renderStorage()
    const flow = await startCleanup(user)
    await user.click(await within(flow).findByRole('button', { name: '下一步' }))
    await user.type(within(flow).getByRole('textbox', { name: '请输入「清理」以确认' }), '清理')
    await user.click(within(flow).getByRole('button', { name: '执行清理' }))
    await within(flow).findByText(/清理进行中/)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(3_500)
    })
    expect(await within(flow).findByText(/当前账号无权查询作业状态，已停止跟踪/)).toBeInTheDocument()
    expect(calls.jobs.length).toBeGreaterThan(0)
    const asked = calls.jobs.length
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000)
    })
    expect(calls.jobs).toHaveLength(asked)
    expect(within(flow).getByRole('button', { name: '完成' })).toBeInTheDocument()
  })

  it('stops asking after ten minutes and says where to look', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) })
    let recovered = false
    const overview = dataOf('storage/overview.captured')
    const completed = { ...dataOf('storage/run.ok'), jobId: dataOf('storage/run.running')['jobId'], attemptCount: 2 }
    const calls = serveStorage({
      overview: [() => ok(recovered ? { ...overview, latestJob: completed } : overview)],
      run: [answer('storage/preview.ok'), answer('storage/run.running')],
      job: [answer('storage/run.running')],
    })
    await renderStorage()
    const flow = await startCleanup(user)
    await user.click(await within(flow).findByRole('button', { name: '下一步' }))
    await user.type(within(flow).getByRole('textbox', { name: '请输入「清理」以确认' }), '清理')
    await user.click(within(flow).getByRole('button', { name: '执行清理' }))
    await within(flow).findByText(/清理进行中/)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60_000 + 6_000)
    })
    expect(await within(flow).findByText(/已等待 10 分钟仍未结束/)).toBeInTheDocument()
    const asked = calls.jobs.length
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000)
    })
    expect(calls.jobs).toHaveLength(asked)
    expect(within(flow).getByRole('button', { name: '完成' })).toBeInTheDocument()
    await user.click(within(flow).getByRole('button', { name: '完成' }))
    recovered = true
    await user.click(screen.getByRole('button', { name: '刷新' }))
    const latest = screen.getByRole('region', { name: '最新作业' })
    expect(await within(latest).findByText('成功')).toBeInTheDocument()
    expect(within(latest).getByText('执行轮次')).toBeInTheDocument()
    expect(within(latest).getByText('库表用量 清理前 / 后')).toBeInTheDocument()
    expect(within(latest).getByText('2')).toBeInTheDocument()
    expect(within(latest).getByText(/可能重复清理/)).toBeInTheDocument()
  }, 60_000)
})

describe('storage page · policies', () => {
  it('saves the days and the switch, warning first when it would delete more [E-G7-25]', async () => {
    const user = userEvent.setup()
    const calls = serveStorage()
    await renderStorage()
    await capacity()
    await user.click(screen.getByRole('button', { name: '编辑 CLICKHOUSE_DWD_TRADE_NORM' }))
    const editor = await dialog('编辑保留策略')
    const days = within(editor).getByRole('textbox', { name: /保留天数/ })
    await user.clear(days)
    await user.type(days, '0')
    await user.click(within(editor).getByRole('button', { name: '保存' }))
    expect(within(editor).getByText('保留天数须为 1–3650 的整数')).toBeInTheDocument()
    await user.clear(days)
    await user.type(days, '45')
    expect(within(editor).getByText(/从 60 天缩短到 45 天/)).toBeInTheDocument()
    expect(within(editor).getByText(/当前/)).toHaveTextContent('当前 60 天 · 启用 → 修改后 45 天 · 启用')
    await user.click(within(editor).getByRole('button', { name: '保存' }))
    expect(within(editor).getByText('保存前请确认上述影响')).toBeInTheDocument()
    expect(calls.saves).toEqual([])
    await user.click(within(editor).getByRole('checkbox', { name: /我已了解/ }))
    await user.click(within(editor).getByRole('button', { name: '保存' }))
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '编辑保留策略' })).not.toBeInTheDocument()
    })
    expect(calls.saves).toEqual([{ id: '5', body: { ttlDays: 45, enabled: true } }])
  })

  it('keeping longer or switching off saves without asking; a refused save says why and keeps the form', async () => {
    const user = userEvent.setup()
    const calls = serveStorage({
      save: [
        () => HttpResponse.json({ code: 400, message: '保留天数必须在 1-3650 之间', success: false }, { status: 400 }),
      ],
    })
    await renderStorage()
    await capacity()
    await user.click(screen.getByRole('button', { name: '编辑 CLICKHOUSE_DWD_TRADE_NORM' }))
    const editor = await dialog('编辑保留策略')
    await user.click(within(editor).getByRole('switch', { name: '参与保留期清理' }))
    expect(within(editor).queryByRole('checkbox', { name: /我已了解/ })).not.toBeInTheDocument()
    await user.click(within(editor).getByRole('button', { name: '保存' }))
    expect(await within(editor).findByText('保存策略失败：保留天数必须在 1-3650 之间')).toBeInTheDocument()
    expect(calls.saves).toEqual([{ id: '5', body: { ttlDays: 60, enabled: false } }])
  })
})
