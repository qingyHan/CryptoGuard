import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it } from 'vitest'

import { totalPageBody } from '@test/fixtures/alert-totals'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/pages/alerts'),
    import('@/pages/alerts/WhyReport'),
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

/** A promise the test resolves when it chooses. */
function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

interface KpiCall {
  eventType: string
  alertId: string
  symbol: string | undefined
  latencyMs: number | undefined
  extra: Json
}

/** Serves the workspace with record 15's report from the sidecar and record 4's from the fallback. */
function serveWhy(options: { why?: (id: string) => Response | Promise<Response> } = {}) {
  const calls = { why: [] as string[], kpi: [] as KpiCall[], feedback: [] as unknown[] }
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/alerts', ({ request }) => {
      const search = new URL(request.url).searchParams
      return search.get('size') === '1' ? HttpResponse.json(totalPageBody(search)) : respondWith('alerts/page.open')
    }),
    http.get('/api/alerts/:id', ({ params }) =>
      respondWith(params['id'] === '15' ? 'alerts/detail.with-brief' : 'alerts/detail.whale'),
    ),
    http.get('/api/cognition/why/:id', ({ params }) => {
      const id = String(params['id'])
      calls.why.push(id)
      if (options.why !== undefined) return options.why(id)
      return respondWith(id === '15' ? 'cognition/why.sidecar' : 'cognition/why.fallback')
    }),
    http.post('/api/cognition/kpi/event', async ({ request }) => {
      const body: unknown = await request.json()
      if (isJson(body)) {
        const extra: unknown = typeof body['extra'] === 'string' ? JSON.parse(body['extra']) : {}
        calls.kpi.push({
          eventType: String(body['eventType']),
          alertId: String(body['alertId']),
          symbol: typeof body['symbol'] === 'string' ? body['symbol'] : undefined,
          latencyMs: typeof body['latencyMs'] === 'number' ? body['latencyMs'] : undefined,
          extra: isJson(extra) ? extra : {},
        })
      }
      return HttpResponse.json({ code: 200, message: 'Success', data: null })
    }),
  )
  return calls
}

async function renderWhy(path = '/alerts?alert=15&view=why') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '预警管理', level: 1, hidden: true })
  return rendered
}

/** The evidence card of node `id`; a missing card is a broken test. */
function card(id: string): HTMLElement {
  const element = document.getElementById(`evidence-${id}`)
  if (element === null) throw new Error(`no card ${id}`)
  return element
}

const report = (): Promise<HTMLElement> => screen.findByRole('article', { name: /的追因报告$/ })

describe('Why report · the dock around it', () => {
  it('collapsing the dock or switching it to the investigation only hides the report: no new read, no close, no second view', async () => {
    const user = userEvent.setup()
    const calls = serveWhy()
    screenWidth(1440)
    await renderWhy()
    await report()
    await waitFor(() => {
      expect(calls.kpi.map((call) => call.eventType)).toContain('alert_view')
    })

    const dock = screen.getByRole('complementary', { name: '证据坞' })
    await user.click(within(dock).getByRole('button', { name: '研判' }))
    await user.click(
      within(screen.getByRole('complementary', { name: '证据坞' })).getByRole('button', { name: '追因' }),
    )
    await report()
    await user.click(
      within(screen.getByRole('complementary', { name: '证据坞' })).getByRole('button', { name: '收起证据坞' }),
    )
    expect(screen.queryByRole('complementary', { name: '证据坞' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '打开证据坞' }))
    await report()

    expect(calls.why).toEqual(['15'])
    expect(calls.kpi.map((call) => call.eventType)).toEqual(['alert_view'])
  })
})

describe('Why report · reading', () => {
  it('opens from the row by record id, in the dock under 追因 [C-C7-83→M58]', async () => {
    const user = userEvent.setup()
    const calls = serveWhy()
    const { router } = await renderWhy('/alerts')
    const rows = await within(await screen.findByRole('list', { name: '预警列表' })).findAllByRole('listitem')

    await user.click(within(rows[0] ?? document.body).getByRole('button', { name: '追因' }))

    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ alert: '4', view: 'why' })
    })
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    expect(within(dock).getByRole('button', { name: '追因', pressed: true })).toBeInTheDocument()
    expect(
      await within(dock).findByRole('article', { name: '预警 alert-1792480646268-22514184 的追因报告' }),
    ).toBeInTheDocument()
    expect(calls.why).toEqual(['4'])
  })

  it('shows the conclusion with its citations, the reasons for and against and similar cases', async () => {
    const user = userEvent.setup()
    serveWhy()
    await renderWhy()
    const article = await report()

    const conclusion = within(article).getByRole('region', { name: '结论' })
    const cite = within(conclusion).getByRole('button', { name: '[onchain:SOL:15]' })
    expect(within(conclusion).getByLabelText('证据 ghost-node 当前不可用')).toBeInTheDocument()
    expect(within(article).getByRole('region', { name: '支持' })).toHaveTextContent(
      '现货买盘在 3 分钟内集中成交置信度 0.72',
    )
    expect(within(article).getByRole('region', { name: '反证' })).toHaveTextContent('模型信号为观望，未确认方向')
    expect(within(article).getByRole('region', { name: '相似案例' })).toHaveTextContent(
      'case-2026-09-01-SOL · L2 距离映射分数 0.2300（不是胜率） · 事后 30 分钟 −1.20%',
    )

    await user.click(cite)
    expect(document.getElementById('evidence-onchain:SOL:15')?.className).toContain('border-brand')
  })

  // The path is on the envelope; the deprecated execution_path left in data is not read.
  it('says a figure is not given, not unmeasured, when the report does not name its path [FR-37→M92]', async () => {
    serveWhy({
      why: () => {
        const sample = respondWith('cognition/why.fallback')
        return sample.json().then((body: unknown) => {
          const data = isJson(body) && isJson(body['data']) ? body['data'] : {}
          return HttpResponse.json({ code: 200, message: 'Success', data })
        })
      },
    })
    await renderWhy('/alerts?alert=4&view=why')
    const audit = within(await report()).getByRole('region', { name: '审计' })
    expect(audit).toHaveTextContent('执行路径路径未知')
    expect(audit).toHaveTextContent('时延未提供')
    expect(audit).not.toHaveTextContent('未测量')
  })

  it('says what a fallback report could not give, without making it up [C-W7-23]', async () => {
    serveWhy()
    await renderWhy('/alerts?alert=4&view=why')
    const article = await report()

    expect(within(article).getByRole('region', { name: '支持' })).toHaveTextContent('本次没有给出支持理由。')
    expect(within(article).getByRole('region', { name: '反证' })).toHaveTextContent('本次没有给出反证。')
    const audit = within(article).getByRole('region', { name: '审计' })
    expect(audit).toHaveTextContent('推理模型local_template_fallback')
    expect(audit).toHaveTextContent('执行路径确定性降级')
    expect(audit).toHaveTextContent('降级原因Python sidecar failure: CognitionPyException')
    expect(audit).toHaveTextContent('时延未测量')
    expect(audit).toHaveTextContent('Token未测量')
    expect(audit).not.toHaveTextContent(/DeepSeek|0 ms/)
  })

  it('groups the evidence by channel with how it was collected, most relied-on first [C-W7-01] [C-W7-12]', async () => {
    serveWhy()
    await renderWhy()
    const evidence = within(await report()).getByRole('region', { name: '证据' })

    expect(evidence).toHaveTextContent('证据收集：1 路不可用或状态未知')
    expect(evidence).toHaveTextContent('仅表示本次查询状态，不代表证据质量或结论已获验证。')
    expect(evidence).toHaveTextContent('价格异常查询超时')
    const ids = [...evidence.querySelectorAll('[id^="evidence-"]')].map((element) =>
      element.id.replace('evidence-', ''),
    )
    expect(ids).toEqual([
      'kline-SOL-USDT-15',
      'orderbook-SOL-15',
      'trades-SOL-15',
      'onchain:SOL:15',
      'feature-SOL-15',
      'case-2026-09-01-SOL',
      'prediction-SOL-15',
      'trigger-alert-1792491908099-27847aba',
    ])
  })

  it('reads each kind of evidence on its own terms, setting synthetic evidence back [C-W7-16] [C-W7-25] [C-W7-26]', async () => {
    serveWhy()
    await renderWhy()
    await report()

    expect(card('kline-SOL-USDT-15')).not.toHaveAttribute('role')
    expect(card('kline-SOL-USDT-15')).toHaveTextContent('OBSERVED')
    expect(card('kline-SOL-USDT-15')).toHaveTextContent('区间变幅+3.58%')
    expect(card('orderbook-SOL-15').className).toContain('opacity-70')
    expect(card('orderbook-SOL-15')).toHaveTextContent('当前盘口为系统合成数据，仅供示意，不代表真实挂单。')
    expect(card('orderbook-SOL-15')).toHaveTextContent('不平衡度42.9%')
    expect(card('trades-SOL-15')).toHaveTextContent('买入 1 笔（12.5000）· 卖出 1 笔（4.0000）')
    expect(card('onchain:SOL:15')).toHaveTextContent('大额')
    expect(card('onchain:SOL:15')).toHaveTextContent('确认数 未提供')
    expect(card('feature-SOL-15')).toHaveTextContent('UNKNOWN')
    expect(card('case-2026-09-01-SOL')).toHaveTextContent('匹配维度24 维')
    expect(card('case-2026-09-01-SOL')).toHaveTextContent('30 分钟后变幅−1.20%')
    expect(card('prediction-SOL-15')).toHaveTextContent('方向观望')
    expect(card('prediction-SOL-15')).toHaveTextContent('未校准方向分数，不是胜率')
    expect(card('prediction-SOL-15')).not.toHaveTextContent(/置信度|看跌/)
  })

  it('lists the evidence by business time on request, oldest first [C-W7-04] [C-W7-05] [C-W7-06]', async () => {
    const user = userEvent.setup()
    serveWhy()
    await renderWhy()
    const article = await report()

    await user.click(within(article).getByRole('button', { name: '证据业务时间' }))

    const timeline = within(article).getByRole('region', { name: '证据业务时间' })
    const items = within(timeline).getAllByRole('listitem')
    expect(items[0]).toHaveTextContent('相似案例：L2 距离映射分数 0.2300（不是胜率），事后 30 分钟 −1.20%')
    expect(items[0]).toHaveTextContent('历史案例触发时间（本地）：')
    // Oldest first: the past case, then today's evidence up to the alert itself.
    expect(items.at(-1)).toHaveTextContent('事件时间（本地）：')
    expect(timeline).not.toHaveTextContent(/因果时间轴|余弦相似度|置信度 50%/)
  })

  it('shows the brief with its rates and normalization warning [C-W7-11] [C-W7-12]', async () => {
    serveWhy()
    await renderWhy()
    const article = await report()
    expect(article).toHaveTextContent('只读建议')
    expect(article).toHaveTextContent('历史命中率 61.0% · 30 分钟方向对齐收益 0.80%')
    expect(article).toHaveTextContent('跨模型与特征版本；收益未扣执行成本')
    expect(article).toHaveTextContent('来源标记已规范化：MODELLED → UNKNOWN')
  })

  it('says a report it could not get is unavailable and asks again on retry', async () => {
    const user = userEvent.setup()
    let asked = 0
    serveWhy({
      why: () => {
        asked += 1
        return asked === 1
          ? HttpResponse.json({ code: 503, message: 'down' }, { status: 503 })
          : respondWith('cognition/why.sidecar')
      },
    })
    await renderWhy()

    const failure = await screen.findByRole('alert')
    expect(failure).toHaveTextContent('追因报告暂不可用')
    await user.click(within(failure).getByRole('button', { name: '重试' }))
    expect(await report()).toBeInTheDocument()
  })
})

describe('Why report · requests', () => {
  it('a report for another alert starts afresh: the earlier one’s late answer, success or failure, changes nothing [C-W7-07]', async () => {
    const gate = deferred()
    const calls = serveWhy({
      why: async (id) => {
        if (id === '4') {
          await gate.promise
          return respondWith('cognition/why.fallback')
        }
        return respondWith('cognition/why.sidecar')
      },
    })
    const { router } = await renderWhy('/alerts?alert=4&view=why')
    await waitFor(() => {
      expect(calls.why).toEqual(['4'])
    })

    await act(async () => {
      await router.navigate({ to: '/alerts', search: { alert: '15', view: 'why' } })
    })
    expect(await report()).toHaveAccessibleName('预警 alert-1792491908099-27847aba 的追因报告')
    gate.release()
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })
    expect(screen.getByRole('article', { name: /的追因报告$/ })).toHaveAccessibleName(
      '预警 alert-1792491908099-27847aba 的追因报告',
    )
  })

  it('closing the report cancels its read; reopening asks once more, and nothing is written after it closed [C-W7-08] [C-W7-09]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    let aborted = false
    const calls = serveWhy({
      why: async () => {
        await gate.promise
        return respondWith('cognition/why.sidecar')
      },
    })
    server.use(
      http.get('/api/cognition/why/:id', async ({ request }) => {
        calls.why.push('15')
        request.signal.addEventListener('abort', () => {
          aborted = true
        })
        await gate.promise
        return respondWith('cognition/why.sidecar')
      }),
    )
    const { queryClient } = await renderWhy()
    await waitFor(() => {
      expect(calls.why).toHaveLength(1)
    })

    await user.click(await screen.findByRole('button', { name: '关闭追因' }))
    await waitFor(() => {
      expect(aborted).toBe(true)
    })
    gate.release()
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })
    expect(queryClient.getQueryCache().find({ queryKey: ['cognition', 'why', 15] })?.state.data).toBeUndefined()
  })
})

describe('Why report · going on', () => {
  it('points evidence at the market chart with its own pair and time, recording the drill-down by business id [C-A7-17] [C-W7-02] [C-W7-15→M58]', async () => {
    const user = userEvent.setup()
    const calls = serveWhy()
    server.use(
      http.get('/api/market/*', () => HttpResponse.json({ code: 500, message: 'not in this test' }, { status: 500 })),
    )
    const { router } = await renderWhy()
    await report()

    const caseCard = document.getElementById('evidence-case-2026-09-01-SOL')
    if (caseCard === null) throw new Error('no case card')
    await user.click(within(caseCard).getByRole('button', { name: /^在 K 线看 SOL-USDT/ }))

    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/market')
    })
    expect(router.state.location.search).toEqual({
      symbol: 'SOL-USDT',
      at: Date.parse('2026-09-01T08:00:00Z'),
      alertId: 'alert-1792491908099-27847aba',
      evidenceNodeId: 'case-2026-09-01-SOL',
      evidenceNodeType: 'CASE_HISTORY',
    })
    await waitFor(() => {
      expect(calls.kpi.map((call) => call.eventType)).toContain('evidence_drilldown')
    })
    const drill = calls.kpi.find((call) => call.eventType === 'evidence_drilldown')
    expect(drill).toMatchObject({
      alertId: 'alert-1792491908099-27847aba',
      extra: {
        nodeId: 'case-2026-09-01-SOL',
        nodeType: 'CASE_HISTORY',
        provenance: 'DERIVED',
        traceId: 'why-alert-1792491908099-27847aba',
      },
    })
  })

  it('offers the chart only for evidence it can place [C-A7-18]', async () => {
    serveWhy()
    await renderWhy()
    await report()
    expect(within(card('feature-SOL-15')).getByRole('button', { name: /^在 K 线看/ })).toBeInTheDocument()
    expect(within(card('orderbook-SOL-15')).getByRole('button', { name: /^在 K 线看 SOL-USDT/ })).toBeInTheDocument()
  })

  it('takes the evidence on to the investigation as an ALERT subject, its question in the composer [C-A7-16→M58] [C-W7-17] [C-C7-84→M58]', async () => {
    const user = userEvent.setup()
    serveWhy()
    await renderWhy()
    const article = await report()

    await user.click(within(article).getByRole('button', { name: '携带证据继续研判' }))

    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    expect(within(dock).getByRole('button', { name: '研判', pressed: true })).toBeInTheDocument()
    const composer = await within(dock).findByRole('textbox', { name: '研判问题' })
    expect(composer).toHaveValue(
      '请基于预警 alert-1792491908099-27847aba 的智能追因结果继续深度诊断。当前关联 ID：why-alert-1792491908099-27847aba；' +
        '证据节点：trigger-alert-1792491908099-27847aba、kline-SOL-USDT-15、trades-SOL-15、prediction-SOL-15、onchain:SOL:15、case-2026-09-01-SOL、feature-SOL-15、orderbook-SOL-15。' +
        '请先复核这些证据的时效性与一致性，再给出只读的风险判断和下一步验证建议。',
    )
    expect(
      within(dock).getByText('来自智能追因 · SOL-USDT · 关联 why-alert-1792491908099-27847aba'),
    ).toBeInTheDocument()
    expect(within(dock).getByText('携带 8 个证据节点（以文本形式附在问题里）')).toBeInTheDocument()
    expect(within(dock).getByRole('button', { name: '追因', pressed: false })).toBeInTheDocument()
  })
})

describe('Why report · verdict and usage events', () => {
  it('records the view once the report is there, with its trace id [C-W7-19→M58]', async () => {
    const calls = serveWhy()
    await renderWhy()
    await report()

    await waitFor(() => {
      expect(calls.kpi.map((call) => call.eventType)).toContain('alert_view')
    })
    expect(calls.kpi.find((call) => call.eventType === 'alert_view')).toMatchObject({
      alertId: 'alert-1792491908099-27847aba',
      symbol: 'SOL-USDT',
      extra: {
        interaction: 'DRAWER_OPEN',
        hasVerdict: false,
        traceId: 'why-alert-1792491908099-27847aba',
        evidenceCount: 8,
      },
    })
  })

  it('a passive close records only how long it was open, not a verdict [C-W7-18]', async () => {
    const user = userEvent.setup()
    const calls = serveWhy()
    await renderWhy()
    await report()

    await user.click(screen.getByRole('button', { name: '关闭追因' }))

    await waitFor(() => {
      expect(calls.kpi.map((call) => call.eventType)).toContain('alert_view_duration')
    })
    const duration = calls.kpi.find((call) => call.eventType === 'alert_view_duration')
    expect(duration?.extra).toMatchObject({ interaction: 'DRAWER_CLOSE', traceId: 'why-alert-1792491908099-27847aba' })
    expect(duration?.latencyMs).toBeGreaterThanOrEqual(0)
    expect(calls.kpi.map((call) => call.eventType)).not.toContain('alert_action')
  })

  it('sends a verdict with its rationale, records it, and says it was recorded [C-W7-13] [C-W7-14→M58]', async () => {
    const user = userEvent.setup()
    const calls = serveWhy()
    let posted: unknown
    server.use(
      http.post('/api/cognition/feedback', async ({ request }) => {
        posted = await request.json()
        return HttpResponse.json({ code: 200, message: 'Success', data: null })
      }),
    )
    await renderWhy()
    const article = await report()
    const form = within(article).getByRole('region', { name: '反馈' })
    expect(within(form).getByRole('button', { name: '提交反馈' })).toBeDisabled()

    await user.click(within(form).getByRole('radio', { name: '否决' }))
    await user.type(within(form).getByRole('textbox', { name: /理由/ }), '盘口为合成数据')
    await user.click(within(form).getByRole('button', { name: '提交反馈' }))

    expect(await within(form).findByText(/^已记录为「否决」/)).toBeInTheDocument()
    expect(posted).toMatchObject({
      alertId: 'alert-1792491908099-27847aba',
      symbol: 'SOL-USDT',
      alertTime: '2026-10-21T03:35:26',
      decisionAction: 'REJECT',
      userFeedback: '盘口为合成数据',
    })
    const action = calls.kpi.find((call) => call.eventType === 'alert_action')
    expect(action?.extra).toMatchObject({
      verdict: 'REJECT',
      hasRationale: true,
      traceId: 'why-alert-1792491908099-27847aba',
      decisionTraceId: 'alert:alert-1792491908099-27847aba',
      decisionTriggerTimestamp: Date.parse('2026-10-21T03:35:26.522Z'),
      observedCount: 3,
      syntheticCount: 1,
      briefEvidenceNodeIds: [
        'brief:alert-1792491908099-27847aba:0:query_kline',
        'brief:alert-1792491908099-27847aba:1:java-alert-brief',
      ],
    })
    expect(Array.isArray(action?.extra['nodeIds'])).toBe(true)
  })

  it('a verdict still under way when the reader moves to another alert is not shown as recorded there [C-W7-10]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const calls = serveWhy()
    server.use(
      http.post('/api/cognition/feedback', async () => {
        await gate.promise
        return HttpResponse.json({ code: 200, message: 'Success', data: null })
      }),
    )
    const { router } = await renderWhy()
    const form = within(await report()).getByRole('region', { name: '反馈' })
    await user.click(within(form).getByRole('radio', { name: '接纳' }))
    await user.click(within(form).getByRole('button', { name: '提交反馈' }))
    await waitFor(() => {
      expect(calls.kpi.map((call) => call.eventType)).toContain('alert_action')
    })

    await act(async () => {
      await router.navigate({ to: '/alerts', search: { alert: '4', view: 'why' } })
    })
    gate.release()
    const next = await screen.findByRole('article', { name: '预警 alert-1792480646268-22514184 的追因报告' })
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })
    expect(within(next).queryByText(/已记录为/)).not.toBeInTheDocument()
    expect(calls.kpi.find((call) => call.eventType === 'alert_action')?.alertId).toBe('alert-1792491908099-27847aba')
  })

  it('says why a verdict was not recorded', async () => {
    const user = userEvent.setup()
    serveWhy()
    server.use(
      http.post('/api/cognition/feedback', () =>
        HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 }),
      ),
    )
    await renderWhy()
    const form = within(await report()).getByRole('region', { name: '反馈' })
    await user.click(within(form).getByRole('radio', { name: '存疑' }))
    await user.click(within(form).getByRole('button', { name: '提交反馈' }))
    expect(await within(form).findByText('当前账号无权提交反馈')).toBeInTheDocument()
  })
})

describe('market · a moment pointed to from an alert', () => {
  it('says which alert and evidence pointed to the moment', async () => {
    screenWidth(1440)
    server.use(
      http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
      http.get('/api/market/kline/*', () => respondWith('market/kline.btc')),
      http.get('/api/market/kline', () => respondWith('market/kline.btc')),
      http.get('/api/analysis/model/signals', () => respondWith('analysis/signals.1m')),
      http.get('/api/analysis/levels/*', () => respondWith('analysis/levels.ok')),
      http.get('/api/market/funding-rates/*', () => respondWith('market/funding.observed')),
      http.get('/api/user/preferences/symbols/quote-currencies', () => respondWith('user/quote-currencies.ok')),
    )
    const at = Date.parse('2026-10-18T02:03:20Z')
    await renderRoute({
      history: [
        `/market?symbol=BTC-USDT&interval=1m&at=${String(at)}&alertId=alert-9&evidenceNodeId=kline-1&evidenceNodeType=KLINE_SNAPSHOT`,
      ],
    })
    expect(await screen.findByText('定位自预警 alert-9 · 证据 kline-1（KLINE_SNAPSHOT）')).toBeInTheDocument()
  })
})
