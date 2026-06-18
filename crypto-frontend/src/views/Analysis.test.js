import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick, ref } from 'vue'
import Analysis from '@/features/analysis/AnalysisWorkspace.vue'
import { useMarketStore } from '@/stores'

const analysisApi = vi.hoisted(() => ({
  getComprehensiveReport: vi.fn(),
  getCorrelationAnalysis: vi.fn(),
  getQualityReport: vi.fn(),
  getPipelineStatus: vi.fn(),
  getBacktestAttribution: vi.fn(),
  getModelSignals: vi.fn(),
  getModelDrift: vi.fn(),
  getModelOutcomes: vi.fn(),
  getModelOutcomeScorecard: vi.fn(),
  getModelGovernance: vi.fn(),
  getTimeframeConfluence: vi.fn(),
  getRiskDecision: vi.fn(),
  getOnChainExchangeFlow: vi.fn()
}))

const marketApi = vi.hoisted(() => ({
  getKlineData: vi.fn()
}))

vi.mock('@/api/analysis', () => analysisApi)
vi.mock('@/api/market', () => marketApi)
vi.mock('@/composables/useECharts', () => ({
  useECharts: () => ({
    chartRef: ref(null),
    setOption: vi.fn(),
    resize: vi.fn()
  })
}))
vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessage: {
      warning: vi.fn(),
      error: vi.fn(),
      success: vi.fn()
    }
  }
})

const makeComponent = (name) => ({
  name,
  template:
    '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
})

const makeStaticComponent = (name) => ({
  name,
  template: '<div></div>'
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  'el-row': makeComponent('ElRow'),
  'el-col': makeComponent('ElCol'),
  'el-card': makeComponent('ElCard'),
  'el-tag': makeComponent('ElTag'),
  'el-button': makeComponent('ElButton'),
  'el-icon': makeComponent('ElIcon'),
  'el-tooltip': makeComponent('ElTooltip'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': makeStaticComponent('ElTableColumn'),
  'el-progress': makeStaticComponent('ElProgress'),
  'el-checkbox-group': makeComponent('ElCheckboxGroup'),
  'el-checkbox-button': makeComponent('ElCheckboxButton'),
  SymbolSelector: makeComponent('SymbolSelector'),
  LoadErrorPlaceholder: {
    template: '<section><slot /></section>'
  },
  AnalysisReportCard: {
    props: ['trend', 'sentiment', 'volatility'],
    template:
      '<section>report {{ trend.direction }} {{ sentiment.sentiment }} {{ volatility.current }}</section>'
  },
  TechnicalIndicatorsPanel: makeStaticComponent('TechnicalIndicatorsPanel'),
  ModelSignalDriftPanel: {
    props: ['signals', 'drifts'],
    template: '<section>model {{ signals.length }} {{ drifts.length }}</section>'
  },
  ModelOutcomePanel: {
    props: [
      'summary',
      'items',
      'scorecards',
      'activeScorecards',
      'recommendation',
      'governance',
      'physicalRegistry',
      'gate',
      'gateHistory'
    ],
    template:
      '<section>outcome {{ summary.hitRate }} {{ items.length }} {{ scorecards.length }} {{ activeScorecards.length }} {{ recommendation.recommendedModel }} {{ gate.selectedModel }} {{ gateHistory.length }} {{ physicalRegistry.status }}</section>'
  },
  MultiTimeframeConfluencePanel: {
    props: ['data'],
    template:
      '<section>confluence {{ data.signal }} {{ data.availableCount }}/{{ data.expectedCount }}</section>'
  },
  RiskDecisionPanel: {
    props: ['data'],
    template: '<section>risk {{ data.decisionStatus }} {{ data.action }}</section>'
  },
  OnChainExchangeFlowPanel: {
    props: ['flow'],
    template:
      '<section>onchain {{ flow.status }} {{ flow.summary.netflow_usd }} {{ flow.items.length }}</section>'
  },
  SentimentDriversPanel: makeStaticComponent('SentimentDriversPanel'),
  BacktestAttributionPanel: makeStaticComponent('BacktestAttributionPanel'),
  DataQualityPanel: {
    props: [
      'stats',
      'sourceHealth',
      'incident',
      'remediation',
      'remediationHistory',
      'manualOverride',
      'acknowledgement'
    ],
    template:
      '<section>dq {{ stats.avgScore }} {{ sourceHealth.globalCoverage }} {{ incident.status }} {{ remediation.action }} {{ remediationHistory.length }} {{ manualOverride.action }} {{ acknowledgement.operator }}</section>'
  },
  Refresh: makeStaticComponent('RefreshIcon'),
  QuestionFilled: makeStaticComponent('QuestionFilledIcon')
}

function mockHappyPath() {
  analysisApi.getComprehensiveReport.mockResolvedValue({
    data: {
      trend: {
        direction: '上涨',
        strength: 75,
        currentPrice: 100,
        ma20: 95
      },
      indicators: {
        rsi: 55,
        macd: { dif: 1.2, dea: 0.8, macd: 0.4 },
        bollinger: { upper: 110, middle: 100, lower: 90 },
        kdj: { k: 60, d: 58, j: 64 }
      },
      levels: {
        support: 95,
        resistance: 105,
        currentPrice: 100
      },
      sentiment: {
        sentiment: '乐观',
        rsi: 55
      },
      volatility: {
        currentVolatility: 0.02,
        averageVolatility: 0.015
      },
      anomalies: {
        method: 'EWMA/CUSUM',
        windowMinutes: 30,
        totalAnomalies: 1,
        priceAnomalies: [],
        volumeAnomalies: []
      },
      generatedAt: '2026-04-20T00:00:00Z'
    }
  })
  analysisApi.getCorrelationAnalysis.mockResolvedValue({
    data: {
      matrix: [
        [1, 0.8],
        [0.8, 1]
      ]
    }
  })
  analysisApi.getQualityReport.mockResolvedValue({
    data: {
      avgDqScore: 0.97,
      avgMissingRate: 0.01,
      avgOutlierRate: 0.02,
      avgCoverage: 0.99,
      avgSourceCoverage: 0.93,
      latestSourceHealth: {
        degraded_symbols: 1,
        active_symbols: 10,
        healthy_symbols: 9,
        status: 'HEALTHY'
      },
      incident: {
        status: 'WATCH',
        severity: 'MEDIUM',
        statusReason: 'quarantineWarning=7/5',
        recentQuarantinedEvents: 7
      },
      remediation: {
        active: true,
        action: 'SUPPRESS_SYMBOLS',
        exchange: 'OKX',
        forceLoadShedding: false,
        suppressedSymbolCount: 1
      },
      remediationHistory: [
        {
          changeType: 'ACTIVATED',
          action: 'SUPPRESS_SYMBOLS',
          exchange: 'OKX'
        }
      ],
      manualOverride: {
        active: true,
        action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
        exchange: 'OKX',
        operator: 'ops-amy'
      },
      acknowledgement: {
        active: true,
        operator: 'ops-bob',
        incidentStatus: 'WATCH'
      },
      dqTrend: [],
      sourceTrend: []
    }
  })
  analysisApi.getPipelineStatus.mockResolvedValue({
    data: {
      status: 'HEALTHY',
      kafka: {
        status: 'RUNNING',
        messagesReceived: 120,
        consumerLag: 3
      },
      flink: {
        status: 'RUNNING',
        recordsProcessed: 456
      },
      clickhouse: {
        status: 'RUNNING',
        recordsWritten: 789,
        writesPerSecond: 5.5,
        lastWriteTime: Date.now()
      }
    }
  })
  analysisApi.getModelSignals.mockResolvedValue({
    data: {
      items: [{ signal: 'BUY' }]
    }
  })
  analysisApi.getModelDrift.mockResolvedValue({
    data: {
      items: [{ status: 'HEALTHY' }]
    }
  })
  analysisApi.getModelOutcomes.mockResolvedValue({
    data: {
      hitCount: 2,
      missCount: 1,
      neutralCount: 0,
      hitRate: 66.67,
      avgReturnBps: 8.5,
      avgAlignedReturnBps: 12.3,
      horizonMinutes: 15,
      pathType: 'ACTIVE',
      items: [{ outcome: 'HIT' }]
    }
  })
  analysisApi.getModelOutcomeScorecard.mockResolvedValue({
    data: {
      recommendation: {
        status: 'KEEP_BASELINE',
        recommendedModel: 'stat-v1',
        reason: 'baseline-still-best'
      },
      gate: {
        gateStatus: 'BASELINE_LOCKED',
        gateAction: 'KEEP_BASELINE',
        selectedModel: 'stat-v1',
        recommendedModel: 'stat-v1',
        switchAllowed: true
      },
      gateHistory: [
        {
          changeType: 'STATUS_CHANGED',
          selectedModel: 'stat-v1'
        }
      ],
      items: [{ model_name: 'stat-v1', horizon_minutes: 15, hit_rate: 66.67 }],
      activeItems: [{ model_name: 'stat-v1', horizon_minutes: 15, hit_rate: 70.0 }]
    }
  })
  analysisApi.getModelGovernance.mockResolvedValue({
    data: {
      governance: {
        ready: true,
        decision: {
          status: 'KEEP_CHAMPION'
        }
      },
      physicalRegistry: {
        physicalRegistryEnabled: true,
        ready: true,
        status: 'PASS',
        entries: [
          {
            role: 'baseline',
            modelName: 'stat-v1',
            modelVersion: 'stat-v1.technical-v1'
          }
        ],
        audits: [
          {
            changeType: 'BOOTSTRAPPED',
            modelName: 'stat-v1'
          }
        ],
        reasons: []
      }
    }
  })
  analysisApi.getTimeframeConfluence.mockResolvedValue({
    data: {
      symbol: 'BTC-USDT',
      status: 'CONFIRMED',
      signal: 'BUY',
      dominantDirection: 'BULLISH',
      confidence: 0.82,
      availableCount: 4,
      expectedCount: 4,
      riskFlags: [],
      timeframes: []
    }
  })
  analysisApi.getRiskDecision.mockResolvedValue({
    data: {
      symbol: 'BTC-USDT',
      decisionStatus: 'TRADE_READY',
      riskLevel: 'MEDIUM',
      action: 'PLACE_ORDER',
      side: 'LONG',
      confidence: 0.8,
      reasons: ['confluence-confirmed'],
      riskProfile: {},
      position: {},
      orderIntent: {}
    }
  })
  analysisApi.getOnChainExchangeFlow.mockResolvedValue({
    data: {
      symbol: 'BTC-USDT',
      recentHours: 72,
      evidenceSource: 'ads_onchain_exchange_flow_1h',
      summary: {
        status: 'READY',
        netflow_usd: 1250000,
        latest_signal: 'EXCHANGE_INFLOW'
      },
      items: [
        {
          window_start: '2026-04-20T12:00:00Z',
          netflow_signal: 'EXCHANGE_INFLOW'
        }
      ]
    }
  })
  analysisApi.getBacktestAttribution.mockResolvedValue({ data: null })
  marketApi.getKlineData.mockResolvedValue({
    data: [
      { openTime: '2026-04-20T00:00:00Z', close: 100 },
      { openTime: '2026-04-20T00:01:00Z', close: 101 }
    ]
  })
}

async function mountAnalysis() {
  mockHappyPath()
  const pinia = createPinia()
  setActivePinia(pinia)
  const marketStore = useMarketStore()
  marketStore.symbols = ['BTC-USDT', 'ETH-USDT']
  marketStore.setSelectedSymbol('BTC-USDT')

  const wrapper = shallowMount(Analysis, {
    global: {
      plugins: [pinia],
      stubs
    }
  })

  await flushPromises()
  await nextTick()
  return { wrapper, marketStore }
}

describe('Analysis view', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-04-20T14:00:00Z'))
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('should use the comprehensive report as the primary data source and render governance data', async () => {
    const { wrapper } = await mountAnalysis()

    expect(analysisApi.getComprehensiveReport).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelSignals).toHaveBeenCalledTimes(1)
    expect(analysisApi.getCorrelationAnalysis).toHaveBeenCalledWith(['BTC-USDT', 'ETH-USDT'], 24)
    expect(analysisApi.getQualityReport).toHaveBeenCalledTimes(1)
    expect(analysisApi.getPipelineStatus).toHaveBeenCalledTimes(1)
    expect(analysisApi.getOnChainExchangeFlow).toHaveBeenCalledWith('BTC-USDT', {
      recentHours: 72,
      limit: 24
    })
    expect(analysisApi.getModelDrift).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelOutcomes).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelOutcomeScorecard).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelGovernance).toHaveBeenCalledWith('BTC-USDT', 72)
    expect(marketApi.getKlineData).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('report 上涨 乐观 0.02')
    expect(wrapper.text()).toContain('dq 0.97 0.93 WATCH SUPPRESS_SYMBOLS 1')
    expect(wrapper.text()).toContain('outcome 66.67 1 1 1 stat-v1 stat-v1 1 PASS')
    expect(wrapper.text()).toContain('onchain READY 1250000 1')
    expect(wrapper.text()).toContain('数据管道体征')
  })

  it('should refresh primary, governance, and drift data on different cadences', async () => {
    await mountAnalysis()

    await vi.advanceTimersByTimeAsync(60_000)
    await flushPromises()
    expect(analysisApi.getComprehensiveReport).toHaveBeenCalledTimes(2)
    expect(analysisApi.getModelSignals).toHaveBeenCalledTimes(2)
    expect(analysisApi.getQualityReport).toHaveBeenCalledTimes(1)
    expect(analysisApi.getPipelineStatus).toHaveBeenCalledTimes(1)
    expect(analysisApi.getOnChainExchangeFlow).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelDrift).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelOutcomes).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelOutcomeScorecard).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelGovernance).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(120_000)
    await flushPromises()
    expect(analysisApi.getQualityReport).toHaveBeenCalledTimes(2)
    expect(analysisApi.getPipelineStatus).toHaveBeenCalledTimes(2)
    expect(analysisApi.getOnChainExchangeFlow).toHaveBeenCalledTimes(2)
    expect(analysisApi.getCorrelationAnalysis).toHaveBeenCalledTimes(2)
    expect(marketApi.getKlineData).toHaveBeenCalledTimes(4)
    expect(analysisApi.getModelDrift).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelOutcomes).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelOutcomeScorecard).toHaveBeenCalledTimes(1)
    expect(analysisApi.getModelGovernance).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(120_000)
    await flushPromises()
    expect(analysisApi.getModelDrift).toHaveBeenCalledTimes(2)
    expect(analysisApi.getModelOutcomes).toHaveBeenCalledTimes(2)
    expect(analysisApi.getModelOutcomeScorecard).toHaveBeenCalledTimes(2)
    expect(analysisApi.getModelGovernance).toHaveBeenCalledTimes(2)
  })
})
