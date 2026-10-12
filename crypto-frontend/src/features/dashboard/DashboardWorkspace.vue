<template>
  <!--
    迁移至统一 PageShell：
      - title/eyebrow/description 自动来自 router meta（"运行总览" / OVERVIEW / 一句话）
      - 顶部统计带 DashboardOverviewStrip 作为 #meta（保留原信息密度）
      - 主体内容仍保留：DataPipelineBar / DataQualityPanel / 价格图 / 最新预警
  -->
  <PageShell
    :data-state="dashboardState.state"
    :aria-busy="dashboardState.state === DATA_STATES.LOADING"
  >
    <template #actions>
      <CopilotLaunchButton
        :context="{
          kind: 'OPERATIONS',
          symbol: selectedSymbol,
          sourceRoute: '/dashboard',
          label: '来自运行总览',
          initialMessage: '请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。'
        }"
      />
    </template>

    <template #meta>
      <DashboardOverviewStrip
        :core-data="coreData"
        :data-flow="dataFlow"
        :service-status="serviceStatus"
        :system-status-type="systemStatusType"
        :system-status-text="systemStatusText"
        :current-date-time="currentDateTime"
        @open-alerts="$router.push('/alerts')"
      />
    </template>

    <LoadErrorPlaceholder
      :loading="initialLoading"
      :error="loadError"
      :data-state="dashboardState"
      :warning-text="loadWarning"
      :rows="6"
      skeleton-variant="chart"
      title="仪表盘加载失败"
      @retry="retryLoad"
    >
      <section class="command-section" aria-labelledby="dashboard-health-title">
        <div class="command-section__header">
          <div>
            <span class="command-section__eyebrow">SYSTEM HEALTH</span>
            <h2 id="dashboard-health-title">系统健康与数据可信度</h2>
          </div>
        </div>

        <DataPipelineBar
          :okx-received="dataFlow.okxReceived"
          :kafka-buffered="dataFlow.kafkaBuffered"
          :flink-processed="dataFlow.flinkProcessed"
          :clickhouse-stored="dataFlow.clickhouseStored"
          :alerts-generated="dataFlow.alertsGenerated"
        />

        <el-row :gutter="16" class="dq-section">
          <el-col :xs="24" :lg="24">
            <DataQualityPanel
              :stats="dqStats"
              :source-health="sourceHealth"
              :incident="dqIncident"
              :dq-trend="dqTrend"
              :source-trend="sourceTrend"
            />
          </el-col>
        </el-row>
      </section>

      <section class="command-section" aria-labelledby="dashboard-incidents-title">
        <div class="command-section__header">
          <div>
            <span class="command-section__eyebrow">MARKET INCIDENTS</span>
            <h2 id="dashboard-incidents-title">需要处理的市场事件</h2>
          </div>
        </div>

        <DashboardLatestAlertsCard
          :alerts="latestAlerts"
          :unread-count="unreadAlertCount"
          @open-alerts="$router.push('/alerts')"
        />
      </section>

      <section class="command-section" aria-labelledby="dashboard-watchlist-title">
        <div class="command-section__header">
          <div>
            <span class="command-section__eyebrow">WATCHLIST</span>
            <h2 id="dashboard-watchlist-title">关注行情与价格上下文</h2>
          </div>
        </div>

        <DashboardPriceChartCard
          v-model="selectedSymbol"
          :price-interval="priceInterval"
          :chart-option="priceChartOption"
          :has-data="klineData.length > 0"
          @reload="loadKlineData"
          @symbols-loaded="onSymbolsLoaded"
          @interval-change="changePriceInterval"
        />
      </section>
    </LoadErrorPlaceholder>
  </PageShell>
</template>

<script setup>
import { computed } from 'vue'
import { createDataState, DATA_STATES } from '@/utils/dataState'
import { PageShell } from '@/components/layout'
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import DataPipelineBar from '@/features/dashboard/components/DataPipelineBar.vue'
import DataQualityPanel from '@/features/dashboard/components/DataQualityPanel.vue'
import DashboardLatestAlertsCard from './components/DashboardLatestAlertsCard.vue'
import DashboardOverviewStrip from './components/DashboardOverviewStrip.vue'
import DashboardPriceChartCard from './components/DashboardPriceChartCard.vue'
import { useDashboardWorkspace } from './composables/useDashboardWorkspace'

const {
  initialLoading,
  loadError,
  loadWarning,
  retryLoad,
  coreData,
  dataFlow,
  dqStats,
  dqIncident,
  dqTrend,
  sourceHealth,
  sourceTrend,
  serviceStatus,
  systemStatusType,
  systemStatusText,
  currentDateTime,
  selectedSymbol,
  priceInterval,
  priceChartOption,
  klineData,
  loadKlineData,
  onSymbolsLoaded,
  changePriceInterval,
  latestAlerts,
  unreadAlertCount
} = useDashboardWorkspace()

// Preserve per-source failure classification from the workspace; do not infer
// whole-page availability from the market list alone.
const dashboardState = computed(() =>
  createDataState({
    state: initialLoading.value
      ? DATA_STATES.LOADING
      : loadError.value
        ? DATA_STATES.ERROR
        : loadWarning.value
          ? DATA_STATES.DEGRADED
          : DATA_STATES.SUCCESS,
    retryable: Boolean(loadError.value)
  })
)
</script>

<style scoped lang="scss">
/* PageShell 已统一处理 padding / 背景 / min-height，组件内只保留版式 token */
.dq-section {
  margin-bottom: var(--space-4);
}

.command-section + .command-section {
  margin-top: var(--space-6);
}

.command-section__header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-4);
  margin-bottom: var(--space-3);
}

.command-section__eyebrow {
  color: var(--color-accent-text);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
  font-weight: var(--font-weight-semibold);
  letter-spacing: 0.1em;
}

.command-section__header h2 {
  margin: var(--space-1) 0 0;
  color: var(--color-text-primary);
  font-family: var(--font-display);
  font-size: var(--text-lg);
}

@media (max-width: 768px) {
  .command-section__header {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>
