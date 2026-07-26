<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">🎯 信号后验评估</span>
        <div class="header-tags">
          <el-tag size="small" :type="recommendationTagType">
            {{ recommendation.status || 'NO_DATA' }}
          </el-tag>
          <el-tag size="small" :type="gateTagType">
            {{ gate.gateStatus || 'NO_GATE' }}
          </el-tag>
          <el-tag size="small" :type="registryTagType"> Registry {{ registryStatusText }} </el-tag>
          <el-tag size="small" :type="summary.hitRate >= 55 ? 'success' : 'warning'">
            命中率 {{ formatPercent(summary.hitRate) }}
          </el-tag>
        </div>
      </div>
    </template>

    <div class="summary-grid">
      <div class="summary-item">
        <div class="summary-label">事实口径</div>
        <div class="summary-value">{{ pathTypeText }}</div>
      </div>
      <div class="summary-item">
        <div class="summary-label">评估窗口</div>
        <div class="summary-value">{{ summary.horizonMinutes || 0 }}m</div>
      </div>
      <div class="summary-item">
        <div class="summary-label">命中 / 失误 / 中性</div>
        <div class="summary-value">
          {{ summary.hitCount || 0 }} / {{ summary.missCount || 0 }} /
          {{ summary.neutralCount || 0 }}
        </div>
      </div>
      <div class="summary-item">
        <div class="summary-label">样本数</div>
        <div class="summary-value">{{ summary.sampleCount || 0 }}</div>
        <div class="summary-subtle">{{ summary.observedOutcomeCount || 0 }} 已观测</div>
      </div>
      <div class="summary-item">
        <div class="summary-label">证据覆盖</div>
        <div class="summary-value">{{ formatPercent(summary.outcomeCoverage) }}</div>
        <div class="summary-subtle">Synthetic {{ formatPercent(summary.syntheticExposure) }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">指标口径</div>
        <div class="summary-value">{{ metricScopeText }}</div>
        <div class="summary-subtle">{{ summary.provenance || '-' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">告警反馈采纳率</div>
        <div class="summary-value">
          {{ formatRatioPercent(feedbackKpi.acceptedRecommendationRate) }}
        </div>
        <div class="summary-subtle">
          A/R/U {{ feedbackKpi.acceptCount || 0 }} / {{ feedbackKpi.rejectCount || 0 }} /
          {{ feedbackKpi.unsureCount || feedbackKpi.holdCount || 0 }}
        </div>
        <div class="summary-subtle">MTTD {{ formatDurationSeconds(feedbackKpi.mttdMs) }}</div>
      </div>
      <div class="summary-item">
        <div class="summary-label">平均收益</div>
        <div class="summary-value" :class="getReturnClass(summary.avgReturnBps)">
          {{ formatBps(summary.avgReturnBps) }}
        </div>
      </div>
      <div class="summary-item">
        <div class="summary-label">方向对齐收益</div>
        <div class="summary-value" :class="getReturnClass(summary.avgAlignedReturnBps)">
          {{ formatBps(summary.avgAlignedReturnBps) }}
        </div>
      </div>
      <div class="summary-item">
        <div class="summary-label">最大不利波动</div>
        <div class="summary-value risk">
          {{ formatRiskBps(summary.avgMaxAdverseExcursionBps) }}
        </div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">当前推荐模型</div>
        <div class="summary-value">{{ recommendation.recommendedModel || '-' }}</div>
        <div class="summary-subtle">{{ recommendation.reason || 'no-scorecard-data' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">门控选中模型</div>
        <div class="summary-value">{{ gate.selectedModel || '-' }}</div>
        <div class="summary-subtle">{{ gate.gateAction || 'HOLD_BASELINE' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">治理决策</div>
        <div class="summary-value">{{ governanceDecision.status || 'NO_DECISION' }}</div>
        <div class="summary-subtle">{{ governanceDecision.action || 'WAIT_FOR_SCORECARD' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">模型 Registry</div>
        <div class="summary-value">{{ registryStatusText }}</div>
        <div class="summary-subtle">{{ registrySubtleText }}</div>
      </div>
    </div>

    <div v-if="registryReasonTags.length > 0" class="registry-reasons">
      <el-tag v-for="reason in registryReasonTags" :key="reason" size="small" type="warning">
        {{ reason }}
      </el-tag>
    </div>

    <div class="quality-coverage-section">
      <div class="section-title">决策质量来源覆盖</div>
      <div class="quality-coverage-list">
        <div v-for="source in qualityCoverageRows" :key="source.key" class="quality-source-row">
          <div>
            <div class="quality-source-title">{{ source.title }}</div>
            <div class="quality-source-detail">{{ source.detail }}</div>
            <div v-if="source.footnote" class="quality-source-footnote">{{ source.footnote }}</div>
            <div v-if="source.secondFootnote" class="quality-source-footnote">
              {{ source.secondFootnote }}
            </div>
            <div v-if="source.thirdFootnote" class="quality-source-footnote">
              {{ source.thirdFootnote }}
            </div>
            <div v-if="source.fourthFootnote" class="quality-source-footnote">
              {{ source.fourthFootnote }}
            </div>
            <div v-if="source.fifthFootnote" class="quality-source-footnote">
              {{ source.fifthFootnote }}
            </div>
          </div>
          <div class="quality-source-value">{{ source.value }}</div>
        </div>
      </div>
    </div>

    <div v-if="registryEntryRows.length > 0" class="scorecard-section">
      <div class="section-title">物理模型 Registry</div>
      <el-table :data="registryEntryRows" height="180" stripe>
        <el-table-column prop="role" label="角色" width="90" />
        <el-table-column prop="modelName" label="模型" min-width="120">
          <template #default="{ row }">{{ row.modelName || row.model_name || '-' }}</template>
        </el-table-column>
        <el-table-column prop="modelVersion" label="版本" min-width="150">
          <template #default="{ row }">{{ row.modelVersion || row.model_version || '-' }}</template>
        </el-table-column>
        <el-table-column prop="featureVersion" label="特征版本" min-width="130">
          <template #default="{ row }">{{
            row.featureVersion || row.feature_version || '-'
          }}</template>
        </el-table-column>
        <el-table-column prop="trainingWindow" label="训练窗口" min-width="160">
          <template #default="{ row }">{{
            row.trainingWindow || row.training_window || '-'
          }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column prop="artifactSha256" label="Artifact Hash" min-width="150">
          <template #default="{ row }">{{
            shortHash(row.artifactSha256 || row.artifact_sha256)
          }}</template>
        </el-table-column>
      </el-table>
    </div>

    <div v-if="registryAuditRows.length > 0" class="scorecard-section">
      <div class="section-title">Registry 审计记录</div>
      <el-table :data="registryAuditRows" height="170" stripe>
        <el-table-column prop="createdAt" label="时间" min-width="150">
          <template #default="{ row }">{{ formatTime(row.createdAt || row.created_at) }}</template>
        </el-table-column>
        <el-table-column prop="changeType" label="变更" width="140">
          <template #default="{ row }">{{ row.changeType || row.change_type || '-' }}</template>
        </el-table-column>
        <el-table-column prop="modelName" label="模型" min-width="120">
          <template #default="{ row }">{{ row.modelName || row.model_name || '-' }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column prop="operator" label="操作人" width="110" />
        <el-table-column prop="reason" label="原因" min-width="190" />
      </el-table>
    </div>

    <div v-if="gateHistoryRows.length > 0" class="scorecard-section">
      <div class="section-title">最近门控变更</div>
      <el-table :data="gateHistoryRows" height="180" stripe>
        <el-table-column prop="updatedAt" label="变更时间" min-width="150">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column prop="changeType" label="变更类型" width="130" />
        <el-table-column prop="gateStatus" label="门控状态" width="140" />
        <el-table-column prop="selectedModel" label="选中模型" width="120" />
        <el-table-column prop="recommendedModel" label="推荐模型" width="120" />
      </el-table>
    </div>

    <div v-if="activeScorecardRows.length > 0" class="scorecard-section">
      <div class="section-title">线上生效评分卡</div>
      <el-table :data="activeScorecardRows" height="220" stripe>
        <el-table-column prop="model_name" label="模型" min-width="120">
          <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
        </el-table-column>
        <el-table-column prop="horizon_minutes" label="窗口" width="90">
          <template #default="{ row }"
            >{{ row.horizon_minutes || row.horizonMinutes || 0 }}m</template
          >
        </el-table-column>
        <el-table-column prop="sample_count" label="样本数" width="90">
          <template #default="{ row }">{{ row.sample_count || row.sampleCount || 0 }}</template>
        </el-table-column>
        <el-table-column prop="hit_rate" label="命中率" width="110">
          <template #default="{ row }">{{ formatPercent(row.hit_rate ?? row.hitRate) }}</template>
        </el-table-column>
        <el-table-column prop="avg_aligned_return_bps" label="方向收益(bps)" width="140">
          <template #default="{ row }">
            <span :class="getReturnClass(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps)">
              {{ formatBps(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="gate_status" label="最近门控" min-width="140">
          <template #default="{ row }">{{ row.gate_status || row.gateStatus || '-' }}</template>
        </el-table-column>
      </el-table>
    </div>

    <div v-if="scorecardRows.length > 0" class="scorecard-section">
      <div class="section-title">模型对比评分卡</div>
      <el-table :data="scorecardRows" height="220" stripe>
        <el-table-column prop="model_name" label="模型" min-width="120">
          <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
        </el-table-column>
        <el-table-column prop="horizon_minutes" label="窗口" width="90">
          <template #default="{ row }"
            >{{ row.horizon_minutes || row.horizonMinutes || 0 }}m</template
          >
        </el-table-column>
        <el-table-column prop="sample_count" label="样本数" width="90">
          <template #default="{ row }">{{ row.sample_count || row.sampleCount || 0 }}</template>
        </el-table-column>
        <el-table-column prop="hit_rate" label="命中率" width="110">
          <template #default="{ row }">{{ formatPercent(row.hit_rate ?? row.hitRate) }}</template>
        </el-table-column>
        <el-table-column prop="avg_aligned_return_bps" label="方向收益(bps)" width="140">
          <template #default="{ row }">
            <span :class="getReturnClass(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps)">
              {{ formatBps(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="latest_signal_ts" label="最近信号" min-width="150">
          <template #default="{ row }">
            {{
              formatTime(
                row.latest_signal_ts ||
                  row.latestSignalTs ||
                  row.latest_evaluated_at ||
                  row.latestEvaluatedAt
              )
            }}
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div class="section-title">后验明细</div>
    <el-table :data="outcomeRows" height="260" stripe>
      <el-table-column prop="evaluated_at" label="评估时间" min-width="150">
        <template #default="{ row }">
          {{ formatTime(row.evaluated_at || row.evaluatedAt || row.signal_ts || row.signalTs) }}
        </template>
      </el-table-column>
      <el-table-column prop="model_name" label="模型" width="120">
        <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
      </el-table-column>
      <el-table-column prop="signal" label="信号" width="90">
        <template #default="{ row }">
          <el-tag :type="getSignalTagType(row.signal)">{{ row.signal || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="outcome" label="结果" width="90">
        <template #default="{ row }">
          <el-tag :type="getOutcomeTagType(row.outcome)">{{ row.outcome || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="aligned_return_bps" label="方向收益(bps)" width="140">
        <template #default="{ row }">
          <span :class="getReturnClass(row.aligned_return_bps ?? row.alignedReturnBps)">
            {{ formatBps(row.aligned_return_bps ?? row.alignedReturnBps) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column prop="horizon_minutes" label="窗口" width="90">
        <template #default="{ row }"
          >{{ row.horizon_minutes || row.horizonMinutes || 0 }}m</template
        >
      </el-table-column>
      <el-table-column prop="gate_status" label="门控" width="130">
        <template #default="{ row }">{{ row.gate_status || row.gateStatus || '-' }}</template>
      </el-table-column>
    </el-table>

    <el-empty v-if="!items || items.length === 0" description="暂无后验评估数据" />
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatDateTime } from '@/utils/datetime'

const props = defineProps({
  summary: {
    type: Object,
    default: () => ({})
  },
  items: {
    type: Array,
    default: () => []
  },
  scorecards: {
    type: Array,
    default: () => []
  },
  activeScorecards: {
    type: Array,
    default: () => []
  },
  recommendation: {
    type: Object,
    default: () => ({})
  },
  governance: {
    type: Object,
    default: () => ({})
  },
  physicalRegistry: {
    type: Object,
    default: () => ({})
  },
  gate: {
    type: Object,
    default: () => ({})
  },
  gateHistory: {
    type: Array,
    default: () => []
  },
  feedbackKpi: {
    type: Object,
    default: () => ({})
  }
})

const outcomeRows = computed(() => (props.items || []).slice(0, 12))
const scorecardRows = computed(() => (props.scorecards || []).slice(0, 8))
const activeScorecardRows = computed(() => (props.activeScorecards || []).slice(0, 8))
const gateHistoryRows = computed(() => (props.gateHistory || []).slice(0, 5))
const pathTypeText = computed(() =>
  props.summary?.pathType === 'COMPARE' ? '模型对比路径' : '线上生效路径'
)
const metricScopeText = computed(() =>
  props.summary?.metricScope === 'OBSERVED_OUTCOME' ? '观测结果' : '推断解释'
)
const governanceDecision = computed(() => props.governance?.decision || {})
const registrySnapshot = computed(() => props.physicalRegistry || {})
const registryEntryRows = computed(() => (registrySnapshot.value.entries || []).slice(0, 6))
const registryAuditRows = computed(() => (registrySnapshot.value.audits || []).slice(0, 6))
const registryReasonTags = computed(() => (registrySnapshot.value.reasons || []).slice(0, 4))
const formatPaperTradingScopePart = (value, fallback) => {
  return value && value !== 'ALL' ? value : fallback
}
const paperTradingScopeText = computed(() => {
  const symbol = formatPaperTradingScopePart(
    props.feedbackKpi?.paperTradingScopeSymbol,
    '全部交易对'
  )
  const feedMode = formatPaperTradingScopePart(
    props.feedbackKpi?.paperTradingScopeFeedMode,
    '全部喂数'
  )
  const signalSource = formatPaperTradingScopePart(
    props.feedbackKpi?.paperTradingScopeSignalSource,
    '全部信号'
  )
  const strategyType = formatPaperTradingScopePart(
    props.feedbackKpi?.paperTradingScopeStrategyType,
    '全部策略'
  )
  const interval = formatPaperTradingScopePart(
    props.feedbackKpi?.paperTradingScopeInterval,
    '全部周期'
  )
  const accountId = formatPaperTradingScopePart(
    props.feedbackKpi?.paperTradingScopeAccountId,
    '全部账户'
  )
  return `范围 ${symbol} / ${feedMode} / ${signalSource} / ${strategyType} / ${interval} / ${accountId}`
})
const decisionQualityScopeText = computed(() => {
  const symbol = formatPaperTradingScopePart(
    props.feedbackKpi?.decisionQualityScopeSymbol,
    '全部交易对'
  )
  const horizonValue = props.feedbackKpi?.decisionQualityScopeOutcomeHorizonMinutes
  const horizon = horizonValue && horizonValue !== 'ALL' ? `${horizonValue}m` : '全部窗口'
  const lookbackValue = props.feedbackKpi?.decisionQualityScopeLookbackHours
  const lookback = lookbackValue && lookbackValue !== 'ALL' ? `${lookbackValue}h` : '全部历史'
  const windowAnchor = formatDecisionQualityWindowAnchor(
    props.feedbackKpi?.decisionQualityScopeWindowAnchor
  )
  return `建议级范围 ${symbol} / ${horizon} / ${lookback} / ${windowAnchor}`
})
function formatDecisionQualityWindowAnchor(anchor) {
  if (anchor === 'OUTCOME_EVALUATED_AT_MS') {
    return '完成时间'
  }
  if (anchor === 'DECISION_TRIGGER_TS_MS') {
    return '触发时间'
  }
  return anchor || '触发时间'
}
const paperTradingOutcomeModeText = computed(() => {
  const value = props.feedbackKpi?.paperTradingOutcomeMode
  if (value === 'CUMULATIVE_SNAPSHOT') {
    return '累计快照'
  }
  return value || '未标注'
})
const paperTradingRiskMetricText = computed(() => {
  const value = props.feedbackKpi?.paperTradingRiskMetricType
  if (value === 'SNAPSHOT_MAX_DRAWDOWN') {
    return '累计最大回撤'
  }
  return value || '未标注'
})
const paperTradingFixedHorizonOutcomeModeText = computed(() => {
  const value = props.feedbackKpi?.paperTradingFixedHorizonOutcomeMode
  if (value === 'FIXED_HORIZON') {
    return '固定窗口'
  }
  return value || '未标注'
})
const paperTradingFixedHorizonRiskMetricText = computed(() => {
  const value = props.feedbackKpi?.paperTradingFixedHorizonRiskMetricType
  if (value === 'MAX_ADVERSE_EXCURSION') {
    return 'MAE'
  }
  return value || '未标注'
})
const paperTradingFixedHorizonSummaryText = computed(() => {
  const readinessStatus = props.feedbackKpi?.paperTradingFixedHorizonReadinessStatus
  const readinessReason = props.feedbackKpi?.paperTradingFixedHorizonReadinessReason
  if (readinessStatus === 'UNAVAILABLE') {
    return `${paperTradingFixedHorizonOutcomeModeText.value}读模型不可用 · ${readinessReason || 'fixed_horizon_read_model_unavailable'} · 命中口径 outcome_label=HIT / 全部固定窗口样本`
  }
  const outcomeCount = Number(props.feedbackKpi?.paperTradingFixedHorizonOutcomeCount || 0)
  if (outcomeCount <= 0) {
    return `${paperTradingFixedHorizonOutcomeModeText.value}暂无回放样本 · 待 REALTIME_KLINE 1m entry/exit bar 闭合 · 命中口径 outcome_label=HIT / 全部固定窗口样本`
  }
  return `${paperTradingFixedHorizonOutcomeModeText.value} ${outcomeCount} 条 / 命中 ${formatRatioPercent(
    props.feedbackKpi?.paperTradingFixedHorizonHitRate
  )} · 1m 均收 ${formatBps(
    props.feedbackKpi?.paperTradingFixedHorizonAvgReturnBps
  )} bps / 对齐 ${formatBps(
    props.feedbackKpi?.paperTradingFixedHorizonAvgAlignedReturnBps
  )} bps / ${paperTradingFixedHorizonRiskMetricText.value} ${formatRiskBps(
    props.feedbackKpi?.paperTradingFixedHorizonAvgMaeBps
  )} bps · 命中口径 outcome_label=HIT / 全部固定窗口样本`
})
const formatDecisionQualityReadinessStatus = (status) => {
  if (status === 'READY') return '可审查'
  if (status === 'INSUFFICIENT_SAMPLE') return '样本不足'
  if (status === 'NO_OUTCOME') return '结果缺失'
  if (status === 'HIGH_SYNTHETIC') return '合成偏高'
  return status || '未评估'
}
const decisionQualityReadinessStatusText = computed(() => {
  return formatDecisionQualityReadinessStatus(props.feedbackKpi?.decisionQualityReadinessStatus)
})
const decisionQualityReadinessText = computed(() => {
  const minSuggestionCount = Number(props.feedbackKpi?.decisionQualityMinSuggestionCount || 0)
  const maxSyntheticRate = props.feedbackKpi?.decisionQualityMaxSyntheticOutcomeRate
  const syntheticRate = props.feedbackKpi?.decisionQualitySyntheticOutcomeRate
  return `只读状态 ${decisionQualityReadinessStatusText.value} · 样本阈值 ${minSuggestionCount} · Synthetic 上限 ${formatRatioPercent(
    maxSyntheticRate
  )} · 当前 ${formatRatioPercent(syntheticRate)}`
})
const decisionQualityOutcomeEvaluationText = computed(() => {
  const evaluatedCount = Number(props.feedbackKpi?.decisionQualityOutcomeEvaluatedCount || 0)
  const outcomeCount = Number(props.feedbackKpi?.decisionQualityOutcomeLinkedCount || 0)
  const invalidCount = Number(props.feedbackKpi?.decisionQualityOutcomeEvaluationInvalidCount || 0)
  const latestAt = Number(props.feedbackKpi?.decisionQualityLatestOutcomeEvaluatedAtMs || 0)
  const latestText = latestAt > 0 ? formatMinuteTime(latestAt) : '无'
  return `评估完成 ${formatRatioPercent(
    props.feedbackKpi?.decisionQualityOutcomeEvaluationCoverageRate
  )} · ${evaluatedCount} / ${outcomeCount} · 时序异常 ${formatRatioPercent(
    props.feedbackKpi?.decisionQualityOutcomeEvaluationInvalidRate
  )} · ${invalidCount} / ${evaluatedCount} · 平均滞后 ${formatDurationSeconds(
    props.feedbackKpi?.decisionQualityAvgOutcomeEvaluationLagMs
  )} · 最新完成 ${latestText}`
})
const decisionQualitySourceBreakdownText = computed(() => {
  const rows = Array.isArray(props.feedbackKpi?.decisionQualitySourceBreakdown)
    ? props.feedbackKpi.decisionQualitySourceBreakdown
    : []
  if (rows.length === 0) {
    return ''
  }
  const sourceSummary = rows
    .map((row) => {
      const source = row?.decisionSource || 'UNKNOWN'
      const outcomeLinkedCount = Number(row?.outcomeLinkedCount || 0)
      const suggestionCount = Number(row?.suggestionCount || 0)
      const previousOutcomeLinkedCount = Number(row?.previousOutcomeLinkedCount || 0)
      const previousSuggestionCount = Number(row?.previousSuggestionCount || 0)
      const readinessText = formatDecisionQualityReadinessStatus(row?.readinessStatus)
      const coverageText = `${source} 状态 ${readinessText} · ${formatRatioPercent(
        row?.outcomeLinkedRate
      )} · ${outcomeLinkedCount} / ${suggestionCount} · 上一窗 ${formatRatioPercent(
        row?.previousOutcomeLinkedRate
      )} · ${previousOutcomeLinkedCount} / ${previousSuggestionCount} · 变化 ${formatRatioPointDelta(
        row?.outcomeLinkedRateDelta
      )}`
      if (outcomeLinkedCount <= 0) {
        return `${coverageText} · 质量未闭合`
      }
      const observedCount = Number(row?.observedOutcomeCount || 0)
      const derivedCount = Number(row?.derivedOutcomeCount || 0)
      const syntheticCount = Number(row?.syntheticOutcomeCount || 0)
      const returnSampleCount = Number(row?.outcomeReturnSampleCount || 0)
      const maeSampleCount = Number(row?.outcomeMaeSampleCount || 0)
      const previousReturnSampleCount = Number(row?.previousOutcomeReturnSampleCount || 0)
      const previousMaeSampleCount = Number(row?.previousOutcomeMaeSampleCount || 0)
      return `${coverageText} · 命中 ${formatRatioPercent(
        row?.outcomeHitRate
      )} · 上一窗命中 ${formatRatioPercent(
        row?.previousOutcomeHitRate
      )} · 命中变化 ${formatRatioPointDelta(
        row?.outcomeHitRateDelta
      )} · 对齐 ${formatBps(row?.avgOutcomeAlignedReturnBps)} bps · 上一窗 ${formatBps(
        row?.previousAvgOutcomeAlignedReturnBps
      )} bps · 变化 ${formatBps(row?.avgOutcomeAlignedReturnBpsDelta)} bps · MAE ${formatRiskBps(
        row?.avgOutcomeMaeBps
      )} bps · 上一窗 ${formatRiskBps(row?.previousAvgOutcomeMaeBps)} bps · 变化 ${formatBps(
        row?.avgOutcomeMaeBpsDelta
      )} bps · 分布样本 收益 ${returnSampleCount} / MAE ${maeSampleCount} · 上一窗样本 收益 ${previousReturnSampleCount} / MAE ${previousMaeSampleCount} · 分布 P10/P50 对齐 ${formatBps(row?.p10OutcomeAlignedReturnBps)}/${formatBps(
        row?.p50OutcomeAlignedReturnBps
      )} bps · P95 MAE ${formatRiskBps(
        row?.p95OutcomeMaeBps
      )} bps · OBS/DER/SYN ${observedCount}/${derivedCount}/${syntheticCount} · Synthetic ${formatRatioPercent(
        row?.syntheticOutcomeRate
      )}`
    })
    .join(' ｜ ')
  return `来源分层 ${sourceSummary}`
})
const qualityCoverageRows = computed(() => [
  {
    key: 'model-outcome',
    title: '模型信号',
    value: `${Number(props.summary?.sampleCount || 0)} 条样本 / ${Number(
      props.summary?.observedOutcomeCount || 0
    )} 条观测`,
    detail: `${metricScopeText.value} / ${props.summary?.provenance || '-'}`
  },
  {
    key: 'alert-feedback',
    title: '告警反馈',
    value: `${Number(props.feedbackKpi?.totalDecisions || 0)} 条反馈 / ${formatRatioPercent(
      props.feedbackKpi?.acceptedRecommendationRate
    )} 采纳`,
    detail: `A/R/U ${Number(props.feedbackKpi?.acceptCount || 0)} / ${Number(
      props.feedbackKpi?.rejectCount || 0
    )} / ${Number(
      props.feedbackKpi?.unsureCount || props.feedbackKpi?.holdCount || 0
    )} · MTTD ${formatDurationSeconds(props.feedbackKpi?.mttdMs)}`
  },
  {
    key: 'agent-chat',
    title: 'Agent 对话',
    value: `${Number(props.feedbackKpi?.agentChatCount || 0)} 条回复 / ${formatRatioPercent(
      props.feedbackKpi?.agentGroundedRate
    )} 有证据`,
    detail: `${Number(props.feedbackKpi?.agentGroundedCount || 0)} 有证据 / ${Number(
      props.feedbackKpi?.agentMissingEvidenceCount || 0
    )} 证据不足`,
    footnote: `可追踪 ${formatRatioPercent(props.feedbackKpi?.agentTraceableRate)} · ${Number(
      props.feedbackKpi?.agentTraceableCount || 0
    )} / ${Number(props.feedbackKpi?.agentChatCount || 0)}`,
    secondFootnote: `${Number(props.feedbackKpi?.agentFeedbackCount || 0)} 条反馈 / ${formatRatioPercent(
      props.feedbackKpi?.agentHelpfulRate
    )} 有用 / ${Number(props.feedbackKpi?.agentMisleadingCount || 0)} 误导`,
    thirdFootnote: `采纳 ${formatRatioPercent(props.feedbackKpi?.agentAdoptionRate)} · ${Number(
      props.feedbackKpi?.agentAdoptedCount || 0
    )} 采纳参考 / ${Number(props.feedbackKpi?.agentIgnoredCount || 0)} 忽略`
  },
  {
    key: 'decision-quality-fact',
    title: '建议级闭环',
    value: `${Number(props.feedbackKpi?.decisionQualitySuggestionCount || 0)} 条建议 / ${Number(
      props.feedbackKpi?.decisionQualityFactCount || 0
    )} 条 fact`,
    detail: `反馈闭合 ${formatRatioPercent(
      props.feedbackKpi?.decisionQualityFeedbackLinkedRate
    )} · ${Number(props.feedbackKpi?.decisionQualityFeedbackLinkedCount || 0)} / ${Number(
      props.feedbackKpi?.decisionQualitySuggestionCount || 0
    )}`,
    footnote: `Outcome ${formatRatioPercent(
      props.feedbackKpi?.decisionQualityOutcomeLinkedRate
    )} · ${Number(props.feedbackKpi?.decisionQualityOutcomeLinkedCount || 0)} / ${Number(
      props.feedbackKpi?.decisionQualitySuggestionCount || 0
    )}`,
    secondFootnote: decisionQualityOutcomeEvaluationText.value,
    thirdFootnote: `证据交互 ${formatRatioPercent(
      props.feedbackKpi?.decisionQualityEvidenceLinkedRate
    )} · ${Number(props.feedbackKpi?.decisionQualityEvidenceLinkedCount || 0)} / ${Number(
      props.feedbackKpi?.decisionQualitySuggestionCount || 0
    )}`,
    fourthFootnote: `MODEL_SIGNAL Outcome ${formatRatioPercent(
      props.feedbackKpi?.decisionQualityModelSignalOutcomeLinkedRate
    )} · ${Number(props.feedbackKpi?.decisionQualityModelSignalOutcomeLinkedCount || 0)} / ${Number(
      props.feedbackKpi?.decisionQualityModelSignalSuggestionCount || 0
    )}`,
    fifthFootnote:
      [
        decisionQualityReadinessText.value,
        decisionQualityScopeText.value,
        decisionQualitySourceBreakdownText.value
      ]
        .filter(Boolean)
        .join(' · ') || null
  },
  {
    key: 'paper-trading-signal',
    title: '模拟盘信号',
    value: `${Number(props.feedbackKpi?.paperTradingSignalCount || 0)} 条信号 / ${Number(
      props.feedbackKpi?.paperTradingOutcomeCount || 0
    )} 条结果`,
    detail: `${paperTradingScopeText.value} · 实时 ${formatRatioPercent(
      props.feedbackKpi?.paperTradingRealtimeRate
    )} · ${Number(props.feedbackKpi?.paperTradingRealtimeCount || 0)} 实时 / ${Number(
      props.feedbackKpi?.paperTradingManualCount || 0
    )} 调试 · 可回放 ${formatRatioPercent(
      props.feedbackKpi?.paperTradingTraceableRate
    )} · ${Number(props.feedbackKpi?.paperTradingTraceableCount || 0)} / ${Number(
      props.feedbackKpi?.paperTradingSignalCount || 0
    )}`,
    footnote: `结果口径 ${paperTradingOutcomeModeText.value} · 均收 ${formatSignedPercentValue(
      props.feedbackKpi?.paperTradingAvgReturnPct
    )} / 回撤 ${formatPercent(props.feedbackKpi?.paperTradingAvgMaxDrawdownPct)} / 胜率 ${formatPercent(
      props.feedbackKpi?.paperTradingAvgWinRatePct
    )}`,
    secondFootnote: paperTradingFixedHorizonSummaryText.value,
    thirdFootnote: `方向命中 ${formatRatioPercent(
      props.feedbackKpi?.paperTradingDirectionHitRate
    )} · ${Number(props.feedbackKpi?.paperTradingDirectionHitCount || 0)} / ${Number(
      props.feedbackKpi?.paperTradingDirectionEvaluatedCount || 0
    )}`,
    fourthFootnote: `风险口径 ${paperTradingRiskMetricText.value} · 风险越界 ${formatRatioPercent(
      props.feedbackKpi?.paperTradingRiskBreachRate
    )} · ${Number(props.feedbackKpi?.paperTradingRiskBreachCount || 0)} / ${Number(
      props.feedbackKpi?.paperTradingRiskEvaluatedCount || 0
    )} · 阈值 ${formatPercent(props.feedbackKpi?.paperTradingRiskBreachThresholdPct)}`
  }
])
const registryStatusText = computed(() => {
  if (!registrySnapshot.value.physicalRegistryEnabled) {
    return 'CONFIG_ONLY'
  }
  return registrySnapshot.value.status || (registrySnapshot.value.ready ? 'PASS' : 'FAIL')
})
const registrySubtleText = computed(() => {
  const entries = registryEntryRows.value.length
  const audits = registryAuditRows.value.length
  if (!registrySnapshot.value.physicalRegistryEnabled) {
    return '当前使用配置兜底'
  }
  return `${entries} 个模型条目 / ${audits} 条审计`
})
const recommendationTagType = computed(() => {
  switch (props.recommendation?.status) {
    case 'PROMOTE_CANARY':
      return 'success'
    case 'OBSERVE_CANARY':
    case 'OBSERVE_BEST':
      return 'warning'
    case 'KEEP_BASELINE':
    case 'KEEP_CURRENT':
      return 'info'
    default:
      return 'info'
  }
})
const gateTagType = computed(() => {
  switch (props.gate?.gateStatus) {
    case 'CANARY_PROMOTED':
      return 'success'
    case 'CANARY_OBSERVE':
    case 'MANUAL_REVIEW':
      return 'warning'
    case 'BASELINE_LOCKED':
    case 'FOLLOW_RECOMMENDATION':
      return 'info'
    default:
      return 'info'
  }
})
const registryTagType = computed(() => {
  if (!registrySnapshot.value.physicalRegistryEnabled) {
    return 'info'
  }
  if (registrySnapshot.value.ready || registrySnapshot.value.status === 'PASS') {
    return 'success'
  }
  if (registrySnapshot.value.status === 'CONFIG_FALLBACK') {
    return 'warning'
  }
  return 'danger'
})

const formatTime = (date) => formatDateTime(date, { showDate: true, showSeconds: true })
const formatMinuteTime = (date) => formatDateTime(date, { showDate: true, showSeconds: false })

const formatPercent = (value) => {
  const safe = Number(value || 0)
  return `${safe.toFixed(2)}%`
}

const formatSignedPercentValue = (value) => {
  const safe = Number(value || 0)
  return `${safe >= 0 ? '+' : ''}${safe.toFixed(2)}%`
}

const formatRatioPercent = (value) => {
  const safe = Number(value || 0)
  return `${(safe * 100).toFixed(2)}%`
}

const formatRatioPointDelta = (value) => {
  const safe = Number(value || 0) * 100
  return `${safe >= 0 ? '+' : ''}${safe.toFixed(2)}pct`
}

const formatDurationSeconds = (value) => {
  const safe = Number(value || 0)
  return `${(safe / 1000).toFixed(1)}s`
}

const formatBps = (value) => {
  const safe = Number(value || 0)
  return `${safe >= 0 ? '+' : ''}${safe.toFixed(2)}`
}

const formatRiskBps = (value) => {
  const safe = Math.max(0, Number(value || 0))
  return `${safe.toFixed(2)}`
}

const shortHash = (value) => {
  const text = String(value || '')
  if (!text) return '-'
  return text.length <= 14 ? text : `${text.slice(0, 10)}...${text.slice(-4)}`
}

const getSignalTagType = (signal) => {
  if (signal === 'BUY') return 'success'
  if (signal === 'SELL') return 'danger'
  return 'info'
}

const getOutcomeTagType = (outcome) => {
  if (outcome === 'HIT') return 'success'
  if (outcome === 'MISS') return 'danger'
  return 'info'
}

const getReturnClass = (value) => {
  const safe = Number(value || 0)
  if (safe > 0) return 'positive'
  if (safe < 0) return 'negative'
  return 'neutral'
}
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.header-tags {
  display: flex;
  align-items: center;
  gap: 8px;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: #1e293b;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.scorecard-section {
  margin-bottom: 16px;
}

.registry-reasons {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0 0 16px;
}

.quality-coverage-section {
  margin-bottom: 16px;
}

.quality-coverage-list {
  display: grid;
  gap: 8px;
}

.quality-source-row {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 0;
  border-top: 1px solid #e2e8f0;
}

.quality-source-row:last-child {
  border-bottom: 1px solid #e2e8f0;
}

.quality-source-title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.quality-source-detail {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
}

.quality-source-footnote {
  margin-top: 3px;
  font-size: 12px;
  color: #475569;
}

.quality-source-value {
  flex: 0 0 auto;
  align-self: center;
  font-size: 13px;
  font-weight: 600;
  color: #0f172a;
  text-align: right;
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: #475569;
  margin: 0 0 10px;
}

.summary-item {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  padding: 12px 14px;
}

.summary-label {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 6px;
}

.summary-value {
  font-size: 18px;
  font-weight: 600;
  color: #0f172a;
}

.summary-subtle {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
}

.positive {
  color: #16a34a;
}

.negative {
  color: #dc2626;
}

.neutral {
  color: #475569;
}
</style>
