<template>
  <div class="dashboard">
    <LoadErrorPlaceholder
      :loading="initialLoading"
      :error="loadError"
      :rows="6"
      title="仪表盘加载失败"
      @retry="retryLoad"
    >
      <DashboardOverviewStrip
        :core-data="coreData"
        :data-flow="dataFlow"
        :service-status="serviceStatus"
        :system-status-type="systemStatusType"
        :system-status-text="systemStatusText"
        :current-date-time="currentDateTime"
        @open-alerts="$router.push('/alerts')"
      />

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
  </div>
</template>

<script setup>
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
.dashboard {
  padding: 16px;
  background: linear-gradient(135deg, #f8fafc 0%, #f1f5f9 100%);
  min-height: calc(100vh - 64px);
}

.dq-section {
  margin-bottom: 16px;
}
</style>
