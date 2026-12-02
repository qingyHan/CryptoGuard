import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it } from 'vitest'

import { analysisQueries } from '@/domains/analysis'
import { analysisCapture, envelopeOf, riskWithKnownPosition, riskWithUnknownPosition } from '@test/fixtures/analysis'
import { installViewport } from '@test/intersection'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/pages/analysis'),
    import('@/pages/analysis/ContextSection'),
    import('@/pages/analysis/QualitySection'),
    import('@/pages/analysis/AttributionSection'),
    import('@/shared/charts/chart-model'),
    import('@/shared/ui/dialog/dialog-impl'),
  ])
}, 30_000)

const ok = (data: unknown) => HttpResponse.json(envelopeOf(data))

const KPI = {
  totalDecisions: 10,
  acceptCount: 6,
  rejectCount: 3,
  unsureCount: 1,
  acceptedRecommendationRate: 0.6,
  mttdMs: 15_000,
  agentChatCount: 8,
  agentGroundedRate: 0.75,
  decisionQualitySuggestionCount: 2,
  decisionQualityFactCount: 4,
  decisionQualityOutcomeLinkedRate: 0.5,
  decisionQualityMinSuggestionCount: 30,
  decisionQualityMaxSyntheticOutcomeRate: 0.2,
  decisionQualityReadinessStatus: 'INSUFFICIENT_SAMPLE',
  decisionQualityScopeSymbol: 'BTC-USDT',
  decisionQualityScopeOutcomeHorizonMinutes: '30',
  decisionQualityScopeLookbackHours: '72',
  decisionQualityScopeWindowAnchor: 'OUTCOME_EVALUATED_AT_MS',
  paperTradingRiskEvaluatedCount: 2,
  paperTradingRiskBreachRate: 0.5,
  paperTradingRiskBreachThresholdPct: 2,
  paperTradingFixedHorizonOutcomeCount: 2,
  paperTradingFixedHorizonHitRate: 0.5,
  paperTradingFixedHorizonAvgReturnBps: 12.5,
  paperTradingFixedHorizonAvgAlignedReturnBps: 8.25,
  paperTradingFixedHorizonAvgMaeBps: 4.75,
  decisionQualitySourceBreakdown: [
    {
      decisionSource: 'MODEL_SIGNAL',
      suggestionCount: 2,
      outcomeLinkedCount: 2,
      outcomeLinkedRate: 1,
      outcomeLinkedRateDelta: 0.1667,
      outcomeHitRate: 0.5,
      avgOutcomeAlignedReturnBps: 8.25,
      avgOutcomeAlignedReturnBpsDelta: 1.5,
      syntheticOutcomeRate: 0,
      readinessStatus: 'INSUFFICIENT_SAMPLE',
    },
    { decisionSource: 'AGENT_CHAT', suggestionCount: 1, outcomeLinkedCount: 0, syntheticOutcomeRate: 1 },
  ],
}

interface Served {
  asked: string[]
}

/** Serves the workspace and analysis of BTC-USDT, and records each requested path. */
function serveAnalysis(options: { admin?: boolean } = {}): Served {
  const asked: string[] = []
  const record = (path: string, data: unknown) =>
    http.get(path, ({ request }) => {
      asked.push(new URL(request.url).pathname)
      return ok(data)
    })
  server.use(
    http.post('/api/auth/refresh', () =>
      respondWith(options.admin === true ? 'auth/refresh.admin' : 'auth/refresh.ok'),
    ),
    http.get('/api/market/kline', () => respondWith('market/kline.btc')),
    record('/api/analysis/report/:symbol', analysisCapture('report')),
    record('/api/analysis/timeframe/confluence', analysisCapture('confluence')),
    record('/api/analysis/risk/decision', riskWithUnknownPosition()),
    record('/api/analysis/model/signals', {
      timeframe: '1m',
      effectiveModel: 'rule-baseline',
      items: [
        { ts: '2026-10-20T09:44:00', signal: 'HOLD', score: 0.49 },
        { ts: '2026-10-20T09:45:00', signal: 'BUY', score: 0.71 },
      ],
    }),
    record('/api/analysis/model/governance', analysisCapture('governance')),
    record('/api/analysis/model/drift', {
      items: [{ ts: '2026-10-20T10:00:00', model_name: 'rule-baseline', drift_score: 0, status: 'STABLE' }],
      // As a 2026-11-05 local-stack read gives them.
      thresholds: { windowMinutes: 60, alert: 2.5, warn: 1.5 },
    }),
    record('/api/analysis/model/outcomes', analysisCapture('outcomes')),
    record('/api/analysis/correlation', analysisCapture('correlation')),
    record('/api/analysis/onchain/exchange-flow', analysisCapture('flow')),
    record('/api/cognition/kpi', KPI),
  )
  return { asked }
}

async function renderAnalysis(path = '/analysis') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '深度分析', level: 1 })
  return rendered
}

const panel = (name: string): HTMLElement => screen.getByRole('region', { name })

describe('deep analysis', () => {
  it('answers first: timeframes, risk, model and data trust, each in a sentence', async () => {
    serveAnalysis()
    await renderAnalysis()
    const band = screen.getByRole('list', { name: '结论' })
    await waitFor(() => {
      expect(within(band).getByRole('link', { name: /^多周期：数据不足，覆盖 1 \/ 4 个周期/ })).toBeInTheDocument()
    })
    expect(await within(band).findByRole('link', { name: '风控：仅观察，门禁 未知' })).toHaveAttribute(
      'href',
      '#analysis-risk',
    )
    expect(
      await within(band).findByRole('link', { name: '模型：回滚到冠军模型，在用 rule-baseline' }),
    ).toBeInTheDocument()
    expect(await within(band).findByRole('link', { name: /^数据可信度：可信，质量分/ })).toBeInTheDocument()
  })

  it('does not conclude from a read that failed: a refused risk read is unknown, not the old gate', async () => {
    serveAnalysis()
    const { queryClient, platform } = await renderAnalysis()
    const band = screen.getByRole('list', { name: '结论' })
    expect(await within(band).findByRole('link', { name: '风控：仅观察，门禁 未知' })).toBeInTheDocument()
    server.use(
      http.get('/api/analysis/risk/decision', () =>
        HttpResponse.json({ code: 403, message: 'Access Denied', success: false }, { status: 403 }),
      ),
    )
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: analysisQueries.riskDecision(platform, 'BTC-USDT').queryKey })
    })
    expect(await within(band).findByRole('link', { name: '风控：未读取，门禁未知' })).toBeInTheDocument()
  })

  it('shows the whole risk decision with its gate in words and colour, not a pass it was not told [D-A7-14]', async () => {
    serveAnalysis()
    server.use(http.get('/api/analysis/risk/decision', () => ok(riskWithKnownPosition())))
    await renderAnalysis()
    const gate = await within(panel('实时风控决策')).findByRole('region', { name: '预交易门禁' })
    expect(gate).toHaveTextContent('预交易门禁 通过')
    const view = panel('实时风控决策')
    expect(view).toHaveTextContent('组合敞口50.00%')
    expect(view).toHaveTextContent('VaR 95$66.00')
    expect(view).toHaveTextContent('配置版本risk-v2')
    expect(view).toHaveTextContent('账户适配器TEST_EXCHANGE · 已接入')
    expect(view).toHaveTextContent('意图 开多')
  })

  it('a warned or blocked gate shows its reasons; an unreported gate is not a pass', async () => {
    serveAnalysis()
    const risk = analysisCapture('risk')
    const { accountSnapshot } = riskWithKnownPosition()
    server.use(http.get('/api/analysis/risk/decision', () => ok({ ...risk, accountSnapshot })))
    const first = await renderAnalysis()
    const gate = await within(panel('实时风控决策')).findByRole('region', { name: '预交易门禁' })
    expect(gate).toHaveTextContent('预交易门禁 警告')
    expect(gate).toHaveTextContent('主因：相关性压力系数生效')
    expect(panel('实时风控决策')).toHaveTextContent('多周期共振不可执行（INSUFFICIENT_DATA）')
    expect(panel('实时风控决策')).toHaveTextContent('账户适配器TEST_EXCHANGE · 已接入')

    first.unmount()
    server.use(http.get('/api/analysis/risk/decision', () => ok({ decisionStatus: 'READY' })))
    await renderAnalysis('/analysis?symbol=ETH-USDT')
    expect(await screen.findByText('预交易门禁：后端没有报告门禁状态，不能视为通过。')).toBeInTheDocument()
  })

  it('keeps the market observation but does not allow orders when the account position is unknown', async () => {
    serveAnalysis()
    server.use(http.get('/api/analysis/risk/decision', () => ok(riskWithUnknownPosition())))
    await renderAnalysis()
    const view = panel('实时风控决策')
    const gate = await within(view).findByRole('region', { name: '预交易门禁' })
    expect(gate).toHaveTextContent('预交易门禁 未知（不允许下单）')
    expect(gate).toHaveTextContent('主因：账户持仓未知')
    expect(view).toHaveTextContent('意图 不交易 · 行情方向 上涨 · 置信度 82.6 / 100')
    expect(view).toHaveTextContent('组合敞口未提供（预警 50% · 上限 65%）')
    expect(view).toHaveTextContent('VaR 95未提供')
    expect(view).toHaveTextContent('ES 95未提供')
    expect(view).toHaveTextContent('账户权益未提供')
    expect(view).toHaveTextContent('配置版本risk-v2')
    expect(view).toHaveTextContent('配置来源MYSQL')
    expect(view).toHaveTextContent('账户适配器TEST_EXCHANGE · 持仓不可用')
    expect(view).toHaveTextContent('账户持仓不可用。账户快照无效。')
    expect(view).toHaveTextContent('建议名义本金未提供')
    expect(within(view).queryByRole('list', { name: '订单意图价格梯' })).not.toBeInTheDocument()
    expect(view).not.toHaveTextContent('可执行')
    expect(gate).not.toHaveTextContent('通过')
    expect(screen.getByRole('link', { name: '风控：仅观察，门禁 未知' })).toBeInTheDocument()
  })

  it('withdraws a previous pass on configuration failure and displays only the successful retry', async () => {
    const user = userEvent.setup()
    serveAnalysis()
    server.use(http.get('/api/analysis/risk/decision', () => ok(riskWithKnownPosition())))
    const { queryClient, platform } = await renderAnalysis()
    const view = panel('实时风控决策')
    expect(await within(view).findByRole('region', { name: '预交易门禁' })).toHaveTextContent('预交易门禁 通过')
    expect(screen.getByRole('link', { name: '风控：可执行，门禁 通过' })).toBeInTheDocument()
    server.use(
      http.get('/api/analysis/risk/decision', () =>
        HttpResponse.json({ code: 503, message: '依赖服务暂不可用，请稍后重试' }, { status: 503 }),
      ),
    )
    await act(async () => {
      await queryClient.invalidateQueries({ queryKey: analysisQueries.riskDecision(platform, 'BTC-USDT').queryKey })
    })
    const error = await within(view).findByRole('alert')
    expect(error).toHaveTextContent('风控决策读取失败')
    expect(within(view).queryByRole('region', { name: '预交易门禁' })).not.toBeInTheDocument()
    expect(view).not.toHaveTextContent('可执行')
    expect(screen.getByRole('link', { name: '风控：未读取，门禁未知' })).toBeInTheDocument()
    expect(panel('技术面')).toHaveTextContent('震荡')
    server.use(http.get('/api/analysis/risk/decision', () => ok(riskWithUnknownPosition())))
    await user.click(within(error).getByRole('button', { name: '重试' }))
    expect(await within(view).findByRole('region', { name: '预交易门禁' })).toHaveTextContent('门禁 未知（不允许下单）')
    expect(within(view).queryByRole('alert')).not.toBeInTheDocument()
  })

  it('reads the technicals in words: direction with its arrow, sentiment, five levels, too few samples', async () => {
    serveAnalysis()
    const report = analysisCapture('report')
    server.use(
      http.get('/api/analysis/report/:symbol', () =>
        ok({ ...report, indicators: { ...report.indicators, kdj: null } }),
      ),
    )
    await renderAnalysis()
    const technical = await screen.findByRole('region', { name: '技术面' })
    await within(technical).findByText('震荡')
    expect(within(technical).getByText('中性')).toBeInTheDocument()
    for (const label of ['R2', 'R1', '枢轴', 'S1', 'S2'])
      expect(within(technical).getByRole('rowheader', { name: label })).toBeInTheDocument()
    expect(within(technical).getByText('距当前价 0.79%')).toBeInTheDocument()
    expect(technical).toHaveTextContent('KDJ(9,3,3)样本不足')
    expect(within(technical).queryByText(/强度条|强$/)).not.toBeInTheDocument()
  })

  it('shows how past signals turned out, its window taken from the rows [D-A7-19→M60]', async () => {
    serveAnalysis()
    await renderAnalysis()
    const outcomes = await screen.findByRole('region', { name: '信号后验' })
    await within(outcomes).findByText('多个窗口（5 分钟、15 分钟、60 分钟）')
    expect(outcomes).toHaveTextContent('命中 / 失误 / 中性1 / 2 / 0')
    expect(outcomes).toHaveTextContent('证据覆盖100.00% · 合成占比 未提供')
    expect(outcomes).toHaveTextContent('观测结果 · CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M')
    expect(outcomes).toHaveTextContent('最大不利波动18.08 bps')
    expect(screen.getByRole('region', { name: '模型治理决策' })).toHaveTextContent('回滚到冠军模型')
    expect(screen.getByRole('region', { name: '特征漂移' })).toHaveTextContent('稳定漂移分 0.0000')
    // The backend's own thresholds, not one drawn here.
    expect(screen.getByRole('region', { name: '特征漂移' })).toHaveTextContent(
      '判定：漂移分不低于 1.50 为预警，不低于 2.50 为告警（窗口 60 分钟）。',
    )
  })

  it('says how old the features behind the confluence and the signals are, and when they are stale', async () => {
    serveAnalysis()
    const fresh = new Date(Date.now() - 10 * 60_000).toISOString().slice(0, 19)
    server.use(
      http.get('/api/analysis/model/signals', () =>
        ok({ timeframe: '1m', items: [{ ts: fresh, signal: 'BUY', score: 0.7 }] }),
      ),
    )
    await renderAnalysis()
    // The captured features were last written on 2026-10-20, well before today.
    const confluence = screen.getByRole('region', { name: '多周期共振' })
    expect(await within(confluence).findByText(/^特征快照最新读数在 .*已过时/)).toBeInTheDocument()
    const signals = screen.getByRole('region', { name: '模型信号' })
    expect(await within(signals).findByText(/^模型信号最新读数 .*（10 分钟前）$/)).toBeInTheDocument()
  })

  it('reads the first screen first, the model panels once near the viewport and the market context once opened [D-A7-34→M60]', async () => {
    const user = userEvent.setup()
    const viewport = installViewport()
    try {
      const served = serveAnalysis()
      await renderAnalysis()
      // Every first-screen panel has its data before the reads it must not have made are counted.
      await within(panel('实时风控决策')).findByRole('region', { name: '预交易门禁' })
      await within(screen.getByRole('region', { name: '模型治理决策' })).findByText('回滚到冠军模型')
      await within(screen.getByRole('region', { name: '技术面' })).findByText('震荡')
      await within(screen.getByRole('region', { name: '模型信号' })).findByText(/^买入 1 · 卖出 0/)
      expect(new Set(served.asked)).toEqual(
        new Set([
          '/api/analysis/report/BTC-USDT',
          '/api/analysis/timeframe/confluence',
          '/api/analysis/risk/decision',
          '/api/analysis/model/signals',
          '/api/analysis/model/governance',
        ]),
      )

      act(() => {
        viewport.reveal()
      })
      await within(screen.getByRole('region', { name: '特征漂移' })).findByText(/^漂移分 /, { selector: 'span' })
      await within(screen.getByRole('region', { name: '信号后验' })).findByText(/多个窗口/)
      expect(served.asked).toContain('/api/analysis/model/drift')
      expect(served.asked).toContain('/api/analysis/model/outcomes')
      expect(served.asked).not.toContain('/api/analysis/correlation')
      expect(served.asked).not.toContain('/api/analysis/onchain/exchange-flow')

      await user.click(screen.getByText('市场上下文'))
      // Opening it reads two endpoints and draws their charts; under a loaded full run that can take
      // longer than the default second, so it is given a few.
      await screen.findByRole(
        'region',
        { name: '链上交易所流向' },
        {
          timeout: 5_000,
          onTimeout: (error) => {
            const context = screen.getByText('市场上下文').closest('details')
            error.message += `\nMarket context: ${JSON.stringify({
              open: context?.open,
              text: context?.textContent?.slice(0, 2_000),
              requested: served.asked,
            })}`
            return error
          },
        },
      )
      await screen.findByRole('region', { name: '相关性矩阵' }, { timeout: 5_000 })
      expect(served.asked).toContain('/api/analysis/onchain/exchange-flow')
      expect(served.asked).toContain('/api/analysis/correlation')
      expect(served.asked).not.toContain('/api/cognition/kpi')
    } finally {
      viewport.uninstall()
    }
  })

  it('a panel that fails says so on its own and reads again on retry; the rest stay', async () => {
    const user = userEvent.setup()
    serveAnalysis()
    let fail = true
    server.use(
      http.get('/api/analysis/timeframe/confluence', () =>
        fail ? new HttpResponse(null, { status: 500 }) : ok(analysisCapture('confluence')),
      ),
    )
    await renderAnalysis()
    const confluence = screen.getByRole('region', { name: '多周期共振' })
    expect(await within(confluence).findByText('多周期共振读取失败')).toBeInTheDocument()
    expect(await within(panel('实时风控决策')).findByRole('region', { name: '预交易门禁' })).toBeInTheDocument()
    fail = false
    await user.click(within(confluence).getByRole('button', { name: '重试' }))
    expect(await within(confluence).findByText('数据不足')).toBeInTheDocument()
  })

  it('keeps the pair and timeframe in the address, and a late answer for the old pair never shows', async () => {
    const user = userEvent.setup()
    serveAnalysis()
    let releaseBtc: (() => void) | undefined
    server.use(
      http.get('/api/analysis/report/:symbol', ({ params }) => {
        if (params['symbol'] === 'ETH-USDT') {
          return ok({ ...analysisCapture('report'), trend: { direction: '上涨', currentPrice: 3500 } })
        }
        return new Promise<Response>((resolve) => {
          releaseBtc = () => {
            resolve(ok(analysisCapture('report')))
          }
        })
      }),
    )
    const { router } = await renderAnalysis()
    await user.selectOptions(screen.getByRole('combobox', { name: '交易对' }), 'ETH-USDT')
    await user.click(screen.getByRole('radio', { name: '15m' }))
    expect(router.state.location.search).toMatchObject({ symbol: 'ETH-USDT', tf: '15m' })
    const technical = screen.getByRole('region', { name: '技术面' })
    expect(await within(technical).findByText('上涨')).toBeInTheDocument()
    act(() => {
      releaseBtc?.()
    })
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(within(technical).getByText('上涨')).toBeInTheDocument()
    expect(within(technical).queryByText('震荡')).not.toBeInTheDocument()
  })

  it('asks for the decision-quality KPIs only for ADMIN and OPS', async () => {
    const served = serveAnalysis()
    await renderAnalysis()
    await within(panel('实时风控决策')).findByRole('region', { name: '预交易门禁' })
    expect(screen.queryByText('决策质量')).not.toBeInTheDocument()
    expect(served.asked).not.toContain('/api/cognition/kpi')
  })

  it('shows decision quality as a table of sources, with unclosed quality and the fixed-horizon replay said plainly [D-A7-20→M60] [D-A7-21→M60] [D-A7-22→M60] [D-A7-23→M60]', async () => {
    const user = userEvent.setup()
    const served = serveAnalysis({ admin: true })
    await renderAnalysis()
    await user.click(await screen.findByText('决策质量'))
    const quality = await screen.findByRole('region', { name: '决策质量' })
    const alerts = await within(quality).findByRole('rowheader', { name: '告警反馈' })
    const row = alerts.closest('tr')
    expect(row).toHaveTextContent('采纳率60.00%')
    expect(row).toHaveTextContent('采纳 / 拒绝 / 存疑6 / 3 / 1')
    expect(row).toHaveTextContent('MTTD15.0 秒')
    expect(quality).toHaveTextContent('范围 BTC-USDT / 30m / 72h / 完成时间')
    expect(quality).toHaveTextContent(
      '固定窗口 2 条 / 命中 50.00% · 1m 均收 +12.50 bps / 对齐 +8.25 bps / MAE 4.75 bps',
    )
    expect(quality).toHaveTextContent('风险越界50.00%（阈值 2.00%）')
    const model = within(quality).getByRole('rowheader', { name: 'MODEL_SIGNAL' }).closest('tr')
    expect(model).toHaveTextContent('100.00%（+16.67pct）')
    expect(model).toHaveTextContent('+8.25 bps（+1.50 bps）')
    expect(within(quality).getByRole('rowheader', { name: 'AGENT_CHAT' }).closest('tr')).toHaveTextContent('质量未闭合')
    expect(served.asked).toContain('/api/cognition/kpi')
  })

  it('opens the market context on request: correlation, flow with its evidence, and the comparison states [D-A7-13→M60] [D-A7-15] [D-A7-17] [D-A7-27]', async () => {
    const user = userEvent.setup()
    serveAnalysis()
    server.use(
      http.get('/api/market/kline', ({ request }) =>
        new URL(request.url).searchParams.get('symbol') === 'ETH-USDT'
          ? new HttpResponse(null, { status: 403 })
          : respondWith('market/kline.empty'),
      ),
      http.get('/api/analysis/onchain/exchange-flow', () =>
        ok({
          summary: { status: 'READY', netflowUsd: 1_250_000, whale_count: 1, latestSignal: 'EXCHANGE_INFLOW' },
          labelCoverage: { label_coverage: 0.83 },
          evidenceScore: { score: 87.65, grade: 'STRONG' },
          items: [],
        }),
      ),
    )
    await renderAnalysis('/analysis?compare=BTC-USDT,ETH-USDT')
    await user.click(screen.getByText('市场上下文'))

    const flow = await screen.findByRole('region', { name: '链上交易所流向' })
    await within(flow).findByText(/\+\$1\.25M/)
    expect(flow).toHaveTextContent('EXCHANGE_INFLOW')
    expect(flow).toHaveTextContent('巨鲸转账1')
    expect(flow).toHaveTextContent('证据 强')
    expect(flow).toHaveTextContent('标签覆盖83.0%')
    expect(flow).toHaveTextContent('证据评分87.65')
    expect(flow).toHaveTextContent('净流入交易所，潜在卖压')
    expect(await screen.findByRole('region', { name: '相关性矩阵' })).toHaveTextContent('BTC')

    const comparison = screen.getByRole('region', { name: '多币种走势对比' })
    expect(await within(comparison).findByText('BTC-USDT：暂无行情；ETH-USDT：无访问权限')).toBeInTheDocument()
    await user.click(screen.getByRole('checkbox', { name: 'BTC-USDT' }))
    await user.click(screen.getByRole('checkbox', { name: 'ETH-USDT' }))
    expect(within(comparison).getByText('请选择需要对比的币种。').tagName).toBe('OUTPUT')
  })

  it('attributes a backtest run named in the address, and says when there is no such run', async () => {
    serveAnalysis()
    server.use(
      http.get('/api/analysis/attribution/:runId', ({ params }) =>
        params['runId'] === 'run-1'
          ? ok({
              runId: 'run-1',
              totalReturn: 12.5,
              winRate: 60,
              profitBySignal: [{ signal: 'SELL', count: 5, profit: 125, winRate: 60 }],
            })
          : HttpResponse.json({ code: 40002, message: 'run not found: run-x' }, { status: 404 }),
      ),
    )
    const first = await renderAnalysis('/analysis?run=run-1')
    // Two steps, each one awaited: the section's code arrives (its field), then the run's report.
    expect(await screen.findByRole('textbox', { name: '回测 Run ID' })).toHaveValue('run-1')
    expect(await screen.findByText('12.50%')).toBeInTheDocument()
    expect(screen.getByText('信号贡献（只统计卖出成交）')).toBeInTheDocument()

    first.unmount()
    await renderAnalysis('/analysis?run=run-x')
    expect(await screen.findByRole('textbox', { name: '回测 Run ID' })).toHaveValue('run-x')
    expect(await screen.findByText('未找到回测 run-x')).toBeInTheDocument()
  })
})

/** Candle reads of the comparison that the test answers when it chooses; others answer at once. */
function holdCandles(held: readonly string[]): { release: (symbol: string) => void } {
  const waiting = new Map<string, () => void>()
  server.use(
    http.get('/api/market/kline', async ({ request }): Promise<Response> => {
      const symbol = new URL(request.url).searchParams.get('symbol') ?? ''
      if (!held.includes(symbol)) return respondWith('market/kline.btc')
      return await new Promise<Response>((resolve) => {
        waiting.set(symbol, () => {
          resolve(respondWith('market/kline.btc'))
        })
      })
    }),
  )
  return {
    release: (symbol) => {
      waiting.get(symbol)?.()
    },
  }
}

describe('deep analysis · the price comparison', () => {
  it('keeps the same chart while pairs load, and a cleared selection stays cleared when a late read lands [D-A7-16→M60] [D-A7-26]', async () => {
    const user = userEvent.setup()
    serveAnalysis()
    const candles = holdCandles(['ETH-USDT', 'SOL-USDT'])
    await renderAnalysis('/analysis?compare=ETH-USDT,SOL-USDT')
    await user.click(screen.getByText('市场上下文'))
    const comparison = await screen.findByRole('region', { name: '多币种走势对比' })
    const chart = await within(comparison).findByRole('figure', { name: '多币种走势对比' })
    expect(within(comparison).getByText('ETH-USDT：正在读取；SOL-USDT：正在读取')).toBeInTheDocument()

    act(() => {
      candles.release('ETH-USDT')
    })
    expect(await within(comparison).findByText('SOL-USDT：正在读取')).toBeInTheDocument()
    expect(within(comparison).getByRole('figure', { name: '多币种走势对比' })).toBe(chart)

    await user.click(screen.getByRole('checkbox', { name: 'ETH-USDT' }))
    await user.click(screen.getByRole('checkbox', { name: 'SOL-USDT' }))
    act(() => {
      candles.release('SOL-USDT')
    })
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(within(comparison).getByText('请选择需要对比的币种。')).toBeInTheDocument()
    expect(within(comparison).queryByRole('figure')).not.toBeInTheDocument()
  })

  it('a newer choice of pairs is not overwritten by an older read that lands late [D-A7-29]', async () => {
    const user = userEvent.setup()
    serveAnalysis()
    const candles = holdCandles(['ETH-USDT'])
    const { router } = await renderAnalysis('/analysis?compare=ETH-USDT')
    await user.click(screen.getByText('市场上下文'))
    const comparison = await screen.findByRole('region', { name: '多币种走势对比' })
    await within(comparison).findByText('ETH-USDT：正在读取')

    await user.click(screen.getByRole('checkbox', { name: 'ETH-USDT' }))
    await user.click(screen.getByRole('checkbox', { name: 'SOL-USDT' }))
    act(() => {
      candles.release('ETH-USDT')
    })
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(router.state.location.search).toMatchObject({ compare: 'SOL-USDT' })
    const legend = within(comparison)
      .getAllByRole('listitem')
      .map((item) => item.textContent)
    expect(legend).toEqual(['SOL-USDT'])
  })

  it('leaves no read polling once the page is left [D-A7-30]', async () => {
    serveAnalysis()
    const { router, queryClient } = await renderAnalysis()
    await within(panel('实时风控决策')).findByRole('region', { name: '预交易门禁' })
    await act(async () => {
      await router.navigate({ to: '/settings' })
    })
    await screen.findByRole('heading', { name: '设置', level: 1 })
    const reads = queryClient.getQueryCache().findAll({ queryKey: ['analysis'] })
    expect(reads.length).toBeGreaterThan(0)
    expect(reads.every((read) => read.getObserversCount() === 0)).toBe(true)
  })
})
