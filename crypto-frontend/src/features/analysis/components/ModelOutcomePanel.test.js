import { computed } from 'vue'
import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ModelOutcomePanel from './ModelOutcomePanel.vue'

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="header" /><slot /></section>'
})

const tableStub = {
  props: ['data'],
  setup(props) {
    const serialized = computed(() => JSON.stringify(props.data || []))
    return { serialized }
  },
  template: '<section><slot /><span>{{ serialized }}</span></section>'
}

describe('ModelOutcomePanel', () => {
  it('should render physical model registry readiness and audit evidence', () => {
    const wrapper = shallowMount(ModelOutcomePanel, {
      props: {
        summary: {
          hitRate: 61.5,
          horizonMinutes: 15,
          pathType: 'ACTIVE',
          sampleCount: 24,
          observedOutcomeCount: 20,
          outcomeCoverage: 83.33,
          avgMaxAdverseExcursionBps: 13,
          metricScope: 'OBSERVED_OUTCOME',
          provenance: 'CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M'
        },
        feedbackKpi: {
          totalDecisions: 10,
          acceptCount: 6,
          rejectCount: 3,
          unsureCount: 1,
          acceptedRecommendationRate: 0.6,
          mttdMs: 15000,
          agentChatCount: 5,
          agentGroundedCount: 4,
          agentMissingEvidenceCount: 1,
          agentGroundedRate: 0.8,
          agentTraceableCount: 4,
          agentTraceableRate: 0.8,
          agentFeedbackCount: 3,
          agentHelpfulCount: 2,
          agentMisleadingCount: 1,
          agentHelpfulRate: 0.6667,
          agentAdoptedCount: 2,
          agentIgnoredCount: 1,
          agentAdoptionRate: 0.6667,
          decisionQualityFactCount: 8,
          decisionQualitySuggestionCount: 6,
          decisionQualityFeedbackLinkedCount: 3,
          decisionQualityOutcomeLinkedCount: 2,
          decisionQualityEvidenceLinkedCount: 4,
          decisionQualityFeedbackLinkedRate: 0.5,
          decisionQualityOutcomeLinkedRate: 0.3333,
          decisionQualityEvidenceLinkedRate: 0.6667,
          decisionQualityModelSignalSuggestionCount: 3,
          decisionQualityModelSignalOutcomeLinkedCount: 2,
          decisionQualityModelSignalOutcomeLinkedRate: 0.6667,
          decisionQualityReadinessStatus: 'INSUFFICIENT_SAMPLE',
          decisionQualityReadinessReason: 'suggestion_sample_below_minimum',
          decisionQualityMinSuggestionCount: 30,
          decisionQualityMaxSyntheticOutcomeRate: 0.2,
          decisionQualitySyntheticOutcomeRate: 0.5,
          decisionQualityOutcomeEvaluatedCount: 2,
          decisionQualityOutcomeEvaluationCoverageRate: 1,
          decisionQualityOutcomeEvaluationInvalidCount: 1,
          decisionQualityOutcomeEvaluationInvalidRate: 0.5,
          decisionQualityAvgOutcomeEvaluationLagMs: 60000,
          decisionQualityLatestOutcomeEvaluatedAtMs: 1717000060000,
          decisionQualityScopeSymbol: 'BTC-USDT',
          decisionQualityScopeOutcomeHorizonMinutes: '30',
          decisionQualityScopeLookbackHours: '72',
          decisionQualityScopeWindowAnchor: 'OUTCOME_EVALUATED_AT_MS',
          decisionQualitySourceBreakdown: [
            {
              decisionSource: 'MODEL_SIGNAL',
              suggestionCount: 3,
              feedbackLinkedCount: 0,
              outcomeLinkedCount: 2,
              evidenceLinkedCount: 0,
              feedbackLinkedRate: 0,
              outcomeLinkedRate: 0.6667,
              evidenceLinkedRate: 0,
              previousSuggestionCount: 2,
              previousOutcomeLinkedCount: 1,
              previousOutcomeLinkedRate: 0.5,
              outcomeLinkedRateDelta: 0.1667,
              previousOutcomeHitRate: 0.25,
              outcomeHitRateDelta: 0.25,
              previousAvgOutcomeAlignedReturnBps: 4.25,
              avgOutcomeAlignedReturnBpsDelta: 4,
              previousAvgOutcomeMaeBps: 6.25,
              avgOutcomeMaeBpsDelta: -1.5,
              previousOutcomeReturnSampleCount: 2,
              previousOutcomeMaeSampleCount: 2,
              outcomeHitRate: 0.5,
              avgOutcomeAlignedReturnBps: 8.25,
              avgOutcomeMaeBps: 4.75,
              outcomeReturnSampleCount: 2,
              outcomeMaeSampleCount: 2,
              p10OutcomeAlignedReturnBps: -2.5,
              p50OutcomeAlignedReturnBps: 7.75,
              p95OutcomeMaeBps: 19.5,
              observedOutcomeCount: 0,
              derivedOutcomeCount: 2,
              syntheticOutcomeCount: 0,
              syntheticOutcomeRate: 0,
              readinessStatus: 'INSUFFICIENT_SAMPLE',
              readinessReason: 'suggestion_sample_below_minimum',
              minSuggestionCount: 30,
              maxSyntheticOutcomeRate: 0.2
            },
            {
              decisionSource: 'PAPER_TRADING',
              suggestionCount: 2,
              feedbackLinkedCount: 1,
              outcomeLinkedCount: 1,
              evidenceLinkedCount: 1,
              feedbackLinkedRate: 0.5,
              outcomeLinkedRate: 0.5,
              evidenceLinkedRate: 0.5,
              previousSuggestionCount: 4,
              previousOutcomeLinkedCount: 1,
              previousOutcomeLinkedRate: 0.25,
              outcomeLinkedRateDelta: 0.25,
              previousOutcomeHitRate: 0.5,
              outcomeHitRateDelta: 0.5,
              previousAvgOutcomeAlignedReturnBps: -1,
              avgOutcomeAlignedReturnBpsDelta: 13.5,
              previousAvgOutcomeMaeBps: 9,
              avgOutcomeMaeBpsDelta: -3,
              previousOutcomeReturnSampleCount: 1,
              previousOutcomeMaeSampleCount: 1,
              outcomeHitRate: 1,
              avgOutcomeAlignedReturnBps: 12.5,
              avgOutcomeMaeBps: 6,
              outcomeReturnSampleCount: 1,
              outcomeMaeSampleCount: 1,
              p10OutcomeAlignedReturnBps: 4,
              p50OutcomeAlignedReturnBps: 12.5,
              p95OutcomeMaeBps: 18,
              observedOutcomeCount: 0,
              derivedOutcomeCount: 0,
              syntheticOutcomeCount: 1,
              syntheticOutcomeRate: 1,
              readinessStatus: 'HIGH_SYNTHETIC',
              readinessReason: 'synthetic_outcome_rate_above_threshold',
              minSuggestionCount: 30,
              maxSyntheticOutcomeRate: 0.2
            },
            {
              decisionSource: 'AGENT_CHAT',
              suggestionCount: 1,
              feedbackLinkedCount: 1,
              outcomeLinkedCount: 0,
              evidenceLinkedCount: 1,
              feedbackLinkedRate: 1,
              outcomeLinkedRate: 0,
              evidenceLinkedRate: 1,
              previousSuggestionCount: 0,
              previousOutcomeLinkedCount: 0,
              previousOutcomeLinkedRate: 0,
              outcomeLinkedRateDelta: 0,
              previousOutcomeHitRate: 0,
              outcomeHitRateDelta: 0,
              previousAvgOutcomeAlignedReturnBps: 0,
              avgOutcomeAlignedReturnBpsDelta: 0,
              previousAvgOutcomeMaeBps: 0,
              avgOutcomeMaeBpsDelta: 0,
              previousOutcomeReturnSampleCount: 0,
              previousOutcomeMaeSampleCount: 0,
              outcomeHitRate: 0,
              avgOutcomeAlignedReturnBps: 0,
              avgOutcomeMaeBps: 0,
              outcomeReturnSampleCount: 0,
              outcomeMaeSampleCount: 0,
              p10OutcomeAlignedReturnBps: 0,
              p50OutcomeAlignedReturnBps: 0,
              p95OutcomeMaeBps: 0,
              observedOutcomeCount: 0,
              derivedOutcomeCount: 0,
              syntheticOutcomeCount: 0,
              syntheticOutcomeRate: 0,
              readinessStatus: 'INSUFFICIENT_SAMPLE',
              readinessReason: 'suggestion_sample_below_minimum',
              minSuggestionCount: 30,
              maxSyntheticOutcomeRate: 0.2
            }
          ],
          paperTradingSignalCount: 3,
          paperTradingRealtimeCount: 2,
          paperTradingManualCount: 1,
          paperTradingRealtimeRate: 0.6667,
          paperTradingTraceableCount: 2,
          paperTradingTraceableRate: 0.6667,
          paperTradingOutcomeCount: 2,
          paperTradingAvgReturnPct: 1.85,
          paperTradingAvgMaxDrawdownPct: 0.55,
          paperTradingAvgWinRatePct: 50,
          paperTradingDirectionEvaluatedCount: 2,
          paperTradingDirectionHitCount: 1,
          paperTradingDirectionHitRate: 0.5,
          paperTradingRiskEvaluatedCount: 2,
          paperTradingRiskBreachCount: 1,
          paperTradingRiskBreachRate: 0.5,
          paperTradingRiskBreachThresholdPct: 2,
          paperTradingOutcomeMode: 'CUMULATIVE_SNAPSHOT',
          paperTradingRiskMetricType: 'SNAPSHOT_MAX_DRAWDOWN',
          paperTradingFixedHorizonOutcomeCount: 2,
          paperTradingFixedHorizonHitRate: 0.5,
          paperTradingFixedHorizonAvgReturnBps: 12.5,
          paperTradingFixedHorizonAvgAlignedReturnBps: 8.25,
          paperTradingFixedHorizonAvgMaeBps: 4.75,
          paperTradingFixedHorizonOutcomeMode: 'FIXED_HORIZON',
          paperTradingFixedHorizonRiskMetricType: 'MAX_ADVERSE_EXCURSION',
          paperTradingScopeSymbol: 'BTC-USDT',
          paperTradingScopeFeedMode: 'REALTIME',
          paperTradingScopeSignalSource: 'SYSTEM',
          paperTradingScopeStrategyType: 'MANUAL',
          paperTradingScopeInterval: '1m',
          paperTradingScopeAccountId: 'paper-1234567890'
        },
        items: [],
        scorecards: [],
        activeScorecards: [],
        recommendation: { status: 'KEEP_BASELINE', recommendedModel: 'stat-v1' },
        governance: {
          decision: {
            status: 'ROLLBACK_TO_CHAMPION',
            action: 'KEEP_OR_RESTORE_CHAMPION'
          }
        },
        gate: { gateStatus: 'BASELINE_LOCKED', selectedModel: 'stat-v1' },
        physicalRegistry: {
          physicalRegistryEnabled: true,
          ready: true,
          status: 'PASS',
          entries: [
            {
              role: 'baseline',
              modelName: 'stat-v1',
              modelVersion: 'stat-v1.physical-v2',
              featureVersion: 'technical-1m-v2'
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
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-table': tableStub,
          'el-table-column': true,
          'el-empty': true
        }
      }
    })

    expect(wrapper.text()).toContain('Registry PASS')
    expect(wrapper.text()).toContain('1 个模型条目 / 1 条审计')
    expect(wrapper.text()).toContain('stat-v1.physical-v2')
    expect(wrapper.text()).toContain('BOOTSTRAPPED')
    expect(wrapper.text()).toContain('ROLLBACK_TO_CHAMPION')
    expect(wrapper.text()).toContain('样本数')
    expect(wrapper.text()).toContain('24')
    expect(wrapper.text()).toContain('证据覆盖')
    expect(wrapper.text()).toContain('83.33%')
    expect(wrapper.text()).toContain('观测结果')
    expect(wrapper.text()).toContain('CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M')
    expect(wrapper.text()).toContain('最大不利波动')
    expect(wrapper.text()).toContain('13.00')
    expect(wrapper.text()).toContain('告警反馈采纳率')
    expect(wrapper.text()).toContain('60.00%')
    expect(wrapper.text()).toContain('6 / 3 / 1')
    expect(wrapper.text()).toContain('15.0s')
    expect(wrapper.text()).toContain('决策质量来源覆盖')
    expect(wrapper.text()).toContain('模型信号')
    expect(wrapper.text()).toContain('24 条样本 / 20 条观测')
    expect(wrapper.text()).toContain('告警反馈')
    expect(wrapper.text()).toContain('10 条反馈 / 60.00% 采纳')
    expect(wrapper.text()).toContain('Agent 对话')
    expect(wrapper.text()).toContain('5 条回复 / 80.00% 有证据')
    expect(wrapper.text()).toContain('可追踪 80.00% · 4 / 5')
    expect(wrapper.text()).toContain('4 有证据 / 1 证据不足')
    expect(wrapper.text()).toContain('3 条反馈 / 66.67% 有用 / 1 误导')
    expect(wrapper.text()).toContain('采纳 66.67% · 2 采纳参考 / 1 忽略')
    expect(wrapper.text()).toContain('建议级闭环')
    expect(wrapper.text()).toContain('6 条建议 / 8 条 fact')
    expect(wrapper.text()).toContain('反馈闭合 50.00% · 3 / 6')
    expect(wrapper.text()).toContain('Outcome 33.33% · 2 / 6')
    expect(wrapper.text()).toContain(
      '评估完成 100.00% · 2 / 2 · 时序异常 50.00% · 1 / 2 · 平均滞后 60.0s · 最新完成 2024-05-30 00:27'
    )
    expect(wrapper.text()).toContain('证据交互 66.67% · 4 / 6')
    expect(wrapper.text()).toContain('MODEL_SIGNAL Outcome 66.67% · 2 / 3')
    expect(wrapper.text()).toContain(
      '只读状态 样本不足 · 样本阈值 30 · Synthetic 上限 20.00% · 当前 50.00%'
    )
    expect(wrapper.text()).toContain('建议级范围 BTC-USDT / 30m / 72h / 完成时间')
    expect(wrapper.text()).toContain(
      '来源分层 MODEL_SIGNAL 状态 样本不足 · 66.67% · 2 / 3 · 上一窗 50.00% · 1 / 2 · 变化 +16.67pct · 命中 50.00% · 上一窗命中 25.00% · 命中变化 +25.00pct · 对齐 +8.25 bps · 上一窗 +4.25 bps · 变化 +4.00 bps · MAE 4.75 bps · 上一窗 6.25 bps · 变化 -1.50 bps · 分布样本 收益 2 / MAE 2 · 上一窗样本 收益 2 / MAE 2 · 分布 P10/P50 对齐 -2.50/+7.75 bps · P95 MAE 19.50 bps · OBS/DER/SYN 0/2/0 · Synthetic 0.00% ｜ PAPER_TRADING 状态 合成偏高 · 50.00% · 1 / 2 · 上一窗 25.00% · 1 / 4 · 变化 +25.00pct · 命中 100.00% · 上一窗命中 50.00% · 命中变化 +50.00pct · 对齐 +12.50 bps · 上一窗 -1.00 bps · 变化 +13.50 bps · MAE 6.00 bps · 上一窗 9.00 bps · 变化 -3.00 bps · 分布样本 收益 1 / MAE 1 · 上一窗样本 收益 1 / MAE 1 · 分布 P10/P50 对齐 +4.00/+12.50 bps · P95 MAE 18.00 bps · OBS/DER/SYN 0/0/1 · Synthetic 100.00% ｜ AGENT_CHAT 状态 样本不足 · 0.00% · 0 / 1 · 上一窗 0.00% · 0 / 0 · 变化 +0.00pct · 质量未闭合'
    )
    expect(wrapper.text()).toContain('模拟盘信号')
    expect(wrapper.text()).toContain(
      '范围 BTC-USDT / REALTIME / SYSTEM / MANUAL / 1m / paper-1234567890'
    )
    expect(wrapper.text()).toContain('3 条信号 / 2 条结果')
    expect(wrapper.text()).toContain('实时 66.67% · 2 实时 / 1 调试')
    expect(wrapper.text()).toContain('可回放 66.67% · 2 / 3')
    expect(wrapper.text()).toContain('结果口径 累计快照 · 均收 +1.85% / 回撤 0.55% / 胜率 50.00%')
    expect(wrapper.text()).toContain('固定窗口 2 条 / 命中 50.00%')
    expect(wrapper.text()).toContain('命中口径 outcome_label=HIT / 全部固定窗口样本')
    expect(wrapper.text()).toContain('1m 均收 +12.50 bps / 对齐 +8.25 bps / MAE 4.75 bps')
    expect(wrapper.text()).toContain('方向命中 50.00% · 1 / 2')
    expect(wrapper.text()).toContain('风险口径 累计最大回撤 · 风险越界 50.00% · 1 / 2 · 阈值 2.00%')
    expect(wrapper.text()).toContain('观测结果 / CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M')
  })

  it('should render fixed-horizon no-sample state without fake zero quality metrics', () => {
    const wrapper = shallowMount(ModelOutcomePanel, {
      props: {
        feedbackKpi: {
          paperTradingSignalCount: 1,
          paperTradingOutcomeCount: 0,
          paperTradingFixedHorizonOutcomeCount: 0,
          paperTradingFixedHorizonHitRate: 0,
          paperTradingFixedHorizonAvgReturnBps: 0,
          paperTradingFixedHorizonAvgAlignedReturnBps: 0,
          paperTradingFixedHorizonAvgMaeBps: 0,
          paperTradingFixedHorizonOutcomeMode: 'FIXED_HORIZON',
          paperTradingFixedHorizonRiskMetricType: 'MAX_ADVERSE_EXCURSION'
        }
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-table': tableStub,
          'el-table-column': true,
          'el-empty': true
        }
      }
    })

    expect(wrapper.text()).toContain('固定窗口暂无回放样本')
    expect(wrapper.text()).toContain('待 REALTIME_KLINE 1m entry/exit bar 闭合')
    expect(wrapper.text()).not.toContain('固定窗口 0 条 / 命中 0.00%')
    expect(wrapper.text()).not.toContain('1m 均收 +0.00 bps')
  })

  it('should surface fixed-horizon read model unavailable state', () => {
    const wrapper = shallowMount(ModelOutcomePanel, {
      props: {
        feedbackKpi: {
          paperTradingSignalCount: 1,
          paperTradingOutcomeCount: 0,
          paperTradingFixedHorizonOutcomeCount: 0,
          paperTradingFixedHorizonReadinessStatus: 'UNAVAILABLE',
          paperTradingFixedHorizonReadinessReason: 'fixed_horizon_read_model_unavailable',
          paperTradingFixedHorizonOutcomeMode: 'FIXED_HORIZON',
          paperTradingFixedHorizonRiskMetricType: 'MAX_ADVERSE_EXCURSION'
        }
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-table': tableStub,
          'el-table-column': true,
          'el-empty': true
        }
      }
    })

    expect(wrapper.text()).toContain('固定窗口读模型不可用')
    expect(wrapper.text()).toContain('fixed_horizon_read_model_unavailable')
    expect(wrapper.text()).not.toContain('待 REALTIME_KLINE 1m entry/exit bar 闭合')
    expect(wrapper.text()).not.toContain('固定窗口 0 条 / 命中 0.00%')
  })
})
