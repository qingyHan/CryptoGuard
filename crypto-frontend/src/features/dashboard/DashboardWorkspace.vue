<template>
  <!--
    迁移至统一 PageShell：
      - title/eyebrow/description 自动来自 router meta（"运行总览" / OVERVIEW / 一句话）
      - 顶部统计带 DashboardOverviewStrip 作为 #meta（保留原信息密度）
      - 主体内容仍保留：DataPipelineBar / DataQualityPanel / 价格图 / 最新预警
  -->
  <PageShell>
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
      :rows="6"
      title="仪表盘加载失败"
      @retry="retryLoad"
    >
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

      <DashboardPriceChartCard
        v-model="selectedSymbol"
        :price-interval="priceInterval"
        :chart-option="priceChartOption"
        @reload="loadKlineData"
        @symbols-loaded="onSymbolsLoaded"
        @interval-change="changePriceInterval"
      />

      <DashboardLatestAlertsCard
        :alerts="latestAlerts"
        :unread-count="unreadAlertCount"
        @open-alerts="$router.push('/alerts')"
      />
    </LoadErrorPlaceholder>
  </PageShell>
</template>

<script setup>
import { PageShell } from '@/components/layout'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import DataPipelineBar from '@/components/DataPipelineBar.vue'
import DataQualityPanel from '@/components/DataQualityPanel.vue'
import DashboardLatestAlertsCard from './components/DashboardLatestAlertsCard.vue'
import DashboardOverviewStrip from './components/DashboardOverviewStrip.vue'
import DashboardPriceChartCard from './components/DashboardPriceChartCard.vue'
import { useDashboardWorkspace } from './composables/useDashboardWorkspace'

const {
  initialLoading,
  loadError,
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
  loadKlineData,
  onSymbolsLoaded,
  changePriceInterval,
  latestAlerts,
  unreadAlertCount
} = useDashboardWorkspace()
</script>

<style scoped lang="scss">
/* PageShell 已统一处理 padding / 背景 / min-height，组件内只保留版式 token */
.dq-section {
  margin-bottom: var(--space-4);
}
</style>
