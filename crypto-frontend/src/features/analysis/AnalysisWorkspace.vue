<template>
  <!--
    迁移至 PageShell：
      - title/eyebrow/description 自动来自 router meta
      - 系统状态作为 #actions 槽里的 status chip
      - 交易对选择 / 周期选择 / 刷新按钮均在 #actions
  -->
  <PageShell>
    <template #actions>
      <el-tag
        :type="systemStatus === 'healthy' ? 'success' : 'warning'"
        size="small"
        effect="plain"
      >
        {{ systemStatus === 'healthy' ? '数据正常' : '数据延迟' }}
      </el-tag>
      <SymbolSelector
        v-model="selectedSymbol"
        width="140px"
        @change="loadAnalysisData"
        @symbols-loaded="onSymbolsLoaded"
      />
      <el-segmented
        v-model="selectedModelTimeframe"
        :options="modelTimeframeOptions"
        size="default"
        @change="loadAnalysisData"
      />
      <el-button type="primary" :icon="Refresh" :loading="loading" @click="loadAnalysisData">
        刷新
      </el-button>
      <CopilotLaunchButton
        :context="{
          kind: 'ANALYSIS',
          symbol: selectedSymbol,
          sourceRoute: '/analysis',
          label: `来自深度分析 · ${selectedSymbol}`,
          initialMessage:
            '请复核当前技术指标、模型信号、数据质量和市场上下文，给出证据约束的只读研判。'
        }"
      />
    </template>

    <LoadErrorPlaceholder
      :loading="initialLoading"
      :error="loadError"
      :empty="!initialLoading && !loadError && !marketStore.symbols.length"
      :rows="8"
      skeleton-variant="chart"
      empty-text="尚未配置可分析的交易对"
      empty-action-text="重新加载交易对"
      @retry="loadAnalysisData"
      @empty-action="loadAnalysisData"
    >
      <el-row :gutter="16" class="ops-section">
        <el-col :xs="24" :lg="12">
          <el-card shadow="hover" class="pipeline-card">
            <template #header>
              <div class="card-header">
                <span class="card-title">数据管道体征</span>
                <el-tag :type="getStatusTagType(pipelineSnapshot.overallStatus)" size="small">
                  {{ formatStatusText(pipelineSnapshot.overallStatus) }}
                </el-tag>
              </div>
            </template>
            <div class="pipeline-grid">
              <div class="pipeline-item">
                <div class="pipeline-label">Kafka</div>
                <div class="pipeline-value">
                  {{ formatNumber(pipelineSnapshot.kafkaMessagesReceived) }}
                </div>
                <div class="pipeline-meta">
                  <el-tag :type="getStatusTagType(pipelineSnapshot.kafkaStatus)" size="small">
                    {{ formatStatusText(pipelineSnapshot.kafkaStatus) }}
                  </el-tag>
                  <span>Lag {{ formatNumber(pipelineSnapshot.kafkaLag) }}</span>
                </div>
              </div>
              <div class="pipeline-item">
                <div class="pipeline-label">Flink</div>
                <div class="pipeline-value">
                  {{ formatNumber(pipelineSnapshot.flinkProcessed) }}
                </div>
                <div class="pipeline-meta">
                  <el-tag :type="getStatusTagType(pipelineSnapshot.flinkStatus)" size="small">
                    {{ formatStatusText(pipelineSnapshot.flinkStatus) }}
                  </el-tag>
                </div>
              </div>
              <div class="pipeline-item">
                <div class="pipeline-label">ClickHouse</div>
                <div class="pipeline-value">
                  {{ formatNumber(pipelineSnapshot.clickhouseRecordsWritten) }}
                </div>
                <div class="pipeline-meta">
                  <el-tag :type="getStatusTagType(pipelineSnapshot.clickhouseStatus)" size="small">
                    {{ formatStatusText(pipelineSnapshot.clickhouseStatus) }}
                  </el-tag>
                  <span
                    >{{
                      Number(pipelineSnapshot.clickhouseWritesPerSecond || 0).toFixed(2)
                    }}/s</span
                  >
                </div>
              </div>
              <div class="pipeline-item">
                <div class="pipeline-label">最近写入</div>
                <div class="pipeline-value">
                  {{ formatAgeSeconds(pipelineSnapshot.clickhouseLastWriteTime) }}
                </div>
                <div class="pipeline-meta">
                  <span>全链路状态由 `/monitor/pipeline` 提供</span>
                </div>
              </div>
            </div>
          </el-card>
        </el-col>
        <el-col :xs="24" :lg="12">
          <DataQualityPanel
            :stats="dqStats"
            :source-health="sourceHealth"
            :quarantine="dqQuarantine"
            :incident="dqIncident"
            :remediation="dqRemediation"
            :remediation-history="dqRemediationHistory"
            :manual-override="dqManualOverride"
            :acknowledgement="dqAcknowledgement"
            :dq-trend="dqTrend"
            :source-trend="sourceTrend"
          />
        </el-col>
      </el-row>

      <!-- 综合分析报告卡片 -->
      <el-row :gutter="16" class="report-section">
        <el-col :xs="24" :lg="16">
          <AnalysisReportCard
            :symbol="selectedSymbol"
            :last-update-time="lastUpdateTime"
            :trend="trendData"
            :sentiment="sentimentData"
            :volatility="volatilityData"
          />
        </el-col>
        <el-col :xs="24" :lg="8">
          <SentimentDriversPanel :sentiment="sentimentData" />
        </el-col>
      </el-row>

      <!-- 多周期共振与实时风控 -->
      <el-row :gutter="16" class="analysis-section">
        <el-col :xs="24" :lg="12">
          <MultiTimeframeConfluencePanel :data="timeframeConfluence" />
        </el-col>
        <el-col :xs="24" :lg="12">
          <RiskDecisionPanel :data="riskDecision" />
        </el-col>
      </el-row>

      <el-row :gutter="16" class="analysis-section">
        <el-col :xs="24" :lg="24">
          <OnChainExchangeFlowPanel :flow="onChainExchangeFlow" />
        </el-col>
      </el-row>

      <!-- 技术指标详情 -->
      <div class="analysis-section">
        <TechnicalIndicatorsPanel :indicators="indicators" :current-price="currentPrice" />
      </div>

      <AnalysisMarketContextSection
        v-model="selectedCompareSymbols"
        :levels="levels"
        :current-price="currentPrice"
        :symbols="symbols"
        :correlation-matrix="correlationMatrix"
        :anomaly-data="anomalyData"
        :price-compare-data="priceCompareData"
      />

      <!-- 模型信号与漂移监控 -->
      <el-row :gutter="16" class="analysis-section">
        <el-col :xs="24" :lg="24">
          <ModelSignalDriftPanel :signals="modelSignals" :drifts="modelDrifts" />
        </el-col>
      </el-row>

      <el-row :gutter="16" class="analysis-section">
        <el-col :xs="24" :lg="24">
          <ModelOutcomePanel
            :summary="modelOutcomeSummary"
            :items="modelOutcomes"
            :scorecards="modelOutcomeScorecards"
            :active-scorecards="modelActiveOutcomeScorecards"
            :recommendation="modelOutcomeRecommendation"
            :governance="modelGovernance"
            :physical-registry="modelPhysicalRegistry"
            :gate="modelGate"
            :gate-history="modelGateHistory"
            :feedback-kpi="decisionFeedbackKpi"
          />
        </el-col>
      </el-row>

      <!-- 回测归因分析 -->
      <el-row :gutter="16" class="analysis-section">
        <el-col :xs="24" :lg="24">
          <BacktestAttributionPanel
            :data="attributionData"
            :loading="attributionLoading"
            @load="loadAttributionById"
          />
        </el-col>
      </el-row>
    </LoadErrorPlaceholder>
  </PageShell>
</template>

<script setup>
import { Refresh } from '@element-plus/icons-vue'
import { PageShell } from '@/components/layout'
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import AnalysisReportCard from '@/features/analysis/components/AnalysisReportCard.vue'
import TechnicalIndicatorsPanel from '@/features/analysis/components/TechnicalIndicatorsPanel.vue'
import ModelSignalDriftPanel from '@/features/analysis/components/ModelSignalDriftPanel.vue'
import ModelOutcomePanel from '@/features/analysis/components/ModelOutcomePanel.vue'
import MultiTimeframeConfluencePanel from '@/features/analysis/components/MultiTimeframeConfluencePanel.vue'
import RiskDecisionPanel from '@/features/analysis/components/RiskDecisionPanel.vue'
import OnChainExchangeFlowPanel from '@/features/analysis/components/OnChainExchangeFlowPanel.vue'
import SentimentDriversPanel from '@/features/analysis/components/SentimentDriversPanel.vue'
import BacktestAttributionPanel from '@/features/analysis/components/BacktestAttributionPanel.vue'
import DataQualityPanel from '@/features/dashboard/components/DataQualityPanel.vue'
import AnalysisMarketContextSection from '@/features/analysis/components/AnalysisMarketContextSection.vue'
import { useAnalysisWorkbench } from '@/composables/useAnalysisWorkbench'

const {
  loading,
  initialLoading,
  loadError,
  marketStore,
  selectedSymbol,
  symbols,
  selectedCompareSymbols,
  selectedModelTimeframe,
  modelTimeframeOptions,
  onSymbolsLoaded,
  lastUpdateTime,
  currentPrice,
  attributionLoading,
  attributionData,
  trendData,
  sentimentData,
  volatilityData,
  indicators,
  levels,
  correlationMatrix,
  priceCompareData,
  dqStats,
  sourceHealth,
  dqQuarantine,
  dqIncident,
  dqRemediation,
  dqRemediationHistory,
  dqManualOverride,
  dqAcknowledgement,
  dqTrend,
  sourceTrend,
  pipelineSnapshot,
  anomalyData,
  modelSignals,
  modelDrifts,
  modelOutcomes,
  modelOutcomeScorecards,
  modelActiveOutcomeScorecards,
  modelOutcomeSummary,
  decisionFeedbackKpi,
  modelOutcomeRecommendation,
  modelGovernance,
  modelPhysicalRegistry,
  modelGate,
  modelGateHistory,
  timeframeConfluence,
  riskDecision,
  onChainExchangeFlow,
  systemStatus,
  formatNumber,
  getStatusTagType,
  formatStatusText,
  formatAgeSeconds,
  loadAnalysisData,
  loadAttributionById
} = useAnalysisWorkbench()
</script>

<style scoped>
/* 顶部 header / actions 由 PageShell + #actions 槽统一处理，这里不再自造 */

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.update-time {
  font-size: 12px;
  color: var(--color-text-tertiary);
}

.ops-section {
  margin-bottom: 16px;
}

.pipeline-card {
  min-height: 100%;
}

.pipeline-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.pipeline-item {
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.pipeline-label {
  font-size: 12px;
  color: var(--color-text-secondary);
  font-weight: 600;
}

.pipeline-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

.pipeline-meta {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.analysis-section {
  margin-top: 16px;
}

/* 综合报告: now owned by AnalysisReportCard */

/* 归因统计卡片：now owned by BacktestAttributionPanel */

/* 指标卡片：now owned by TechnicalIndicatorsPanel */

/* 响应式 */
@media (max-width: 768px) {
  .page-header {
    flex-direction: column;
    gap: 12px;
  }

  .header-left {
    width: 100%;
    justify-content: space-between;
  }

  .header-right {
    width: 100%;
    justify-content: flex-start;
  }

  .pipeline-grid {
    grid-template-columns: 1fr;
  }
}
</style>
