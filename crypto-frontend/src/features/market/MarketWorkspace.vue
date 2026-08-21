<template>
  <PageShell>
    <template #actions>
      <div class="market-page-actions">
        <MarketRealtimeToolbar
          :is-live="isLive"
          :ws-connected="wsConnected"
          :ws-reconnecting="wsReconnecting"
          :fallback-available="!loadError"
          :last-update-time="lastUpdateTime"
          :refresh-plan-label="refreshPlan.label"
          :refresh-countdown="refreshCountdown"
          :auto-refresh="autoRefresh"
          :loading="loading"
          @toggle-auto-refresh="toggleAutoRefresh"
          @refresh="refreshData"
        />
        <CopilotLaunchButton
          :context="{
            kind: 'MARKET',
            symbol: currentSymbol,
            sourceRoute: '/market',
            label: `来自行情中心 · ${currentSymbol}`,
            initialMessage:
              '请结合当前 K 线、预警、套利、资金费率和模型特征，对该交易对进行只读研判。'
          }"
        />
      </div>
    </template>

    <template #meta>
      <MarketSummaryStrip
        :market-count="marketData.length"
        :up-count="upCount"
        :down-count="downCount"
        :total-volume="totalVolume"
      />
    </template>

    <div class="market-data-plane" :class="{ 'is-realtime-degraded': !wsConnected }">
      <MarketSourceCompareCard
        v-model:symbol="compareSymbol"
        v-model:selected-sources="selectedSources"
        :symbol-options="compareSymbolOptions"
        :source-options="sourceOptions"
        :source-health="sourceHealth"
        :loading="compareLoading"
        :stats="compareStats"
        :rows="compareRows"
        :display-timestamp="compareDisplayTimestamp"
        @refresh="loadCompareData"
      />

      <el-card class="market-card-container">
        <template #header>
          <div class="card-header">
            <div class="header-left">
              <span class="title">实时行情</span>
              <el-tag size="small" type="info"> {{ marketData.length }} 个交易对 </el-tag>
            </div>
            <div class="header-right">
              <el-input
                v-model="searchKeyword"
                placeholder="搜索交易对"
                size="small"
                style="width: 150px"
                clearable
              >
                <template #prefix>
                  <el-icon><Search /></el-icon>
                </template>
              </el-input>
              <el-select
                v-model="sortBy"
                aria-label="行情排序方式"
                size="small"
                style="width: 120px"
              >
                <el-option label="默认排序" value="default" />
                <el-option label="价格升序" value="price-asc" />
                <el-option label="价格降序" value="price-desc" />
                <el-option label="涨幅排序" value="change-desc" />
                <el-option label="跌幅排序" value="change-asc" />
              </el-select>
              <el-button size="small" @click="openPreferenceDialog">
                <el-icon><Setting /></el-icon>
                自选交易对
              </el-button>
            </div>
          </div>
        </template>

        <MarketTickerGrid
          :items="filteredMarketData"
          :loading="initialLoading"
          :error="loadError"
          :visible-count="visibleCardCount"
          @retry="refreshData"
          @view-detail="viewDetail"
          @load-more="showMoreCards"
        />
      </el-card>

      <MarketFundingInsightCard
        :latest="fundingLatest"
        :history="fundingHistory"
        :count="fundingCount"
        :provenance="fundingProvenance"
        :loading="fundingLoading"
        :error="fundingError"
        @refresh="loadFundingRateHistory"
      />

      <MarketKlineChart
        v-model:symbol="currentSymbol"
        v-model:interval="klineInterval"
        v-model:show-signals="klineShowSignals"
        v-model:show-levels="klineShowLevels"
        :symbol-options="marketData.map((i) => i.symbol)"
        :loading="klineLoading"
        :chart-option="klineChartOption"
        :signal-count="klineSignalCount"
        :has-levels="klineHasLevels"
      />
    </div>

    <el-dialog v-model="preferenceDialogVisible" title="自选交易对" width="520px">
      <div class="preference-hint">
        仅显示你选择的交易对。你可以直接输入交易对，系统会自动校验映射与数据源后加入自选。最多可选
        {{ maxSelectable }} 个。
      </div>
      <div class="custom-symbol-form">
        <el-select
          v-model="customSymbolQuote"
          aria-label="自定义交易对计价货币"
          style="width: 120px"
          clearable
          placeholder="计价"
        >
          <el-option
            v-for="item in quoteCurrencyOptions"
            :key="item.quoteCurrency"
            :label="item.quoteCurrency"
            :value="item.quoteCurrency"
          />
        </el-select>
        <el-input
          v-model="customSymbolInput"
          placeholder="输入 BTCUSDT / BTCUSDC / ETHBTC"
          @keyup.enter="addCustomSymbol"
        />
        <el-button type="primary" :loading="customSymbolAdding" @click="addCustomSymbol">
          自动校验并添加
        </el-button>
      </div>
      <el-checkbox-group v-model="editingSelectedSymbols">
        <el-row :gutter="16">
          <el-col v-for="item in availableSymbolOptions" :key="item.symbol" :span="12">
            <el-checkbox :label="item.symbol" :value="item.symbol">
              {{ item.symbol }}
            </el-checkbox>
          </el-col>
        </el-row>
      </el-checkbox-group>
      <template #footer>
        <el-button @click="preferenceDialogVisible = false"> 取消 </el-button>
        <el-button type="primary" :loading="preferenceSaving" @click="savePreferenceSymbols">
          保存
        </el-button>
      </template>
    </el-dialog>
  </PageShell>
</template>

<script setup>
import { Search, Setting } from '@element-plus/icons-vue'
import { PageShell } from '@/components/layout'
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import MarketTickerGrid from '@/features/market/components/MarketTickerGrid.vue'
import MarketKlineChart from '@/features/market/components/MarketKlineChart.vue'
import MarketRealtimeToolbar from './components/MarketRealtimeToolbar.vue'
import MarketFundingInsightCard from './components/MarketFundingInsightCard.vue'
import MarketSourceCompareCard from './components/MarketSourceCompareCard.vue'
import MarketSummaryStrip from './components/MarketSummaryStrip.vue'
import { useMarketWorkspace } from './composables/useMarketWorkspace'

const {
  isLive,
  wsConnected,
  wsReconnecting,
  lastUpdateTime,
  refreshPlan,
  refreshCountdown,
  autoRefresh,
  loading,
  toggleAutoRefresh,
  refreshData,
  marketData,
  upCount,
  downCount,
  totalVolume,
  compareSymbol,
  selectedSources,
  sourceOptions,
  sourceHealth,
  compareSymbolOptions,
  compareLoading,
  compareStats,
  compareRows,
  compareDisplayTimestamp,
  loadCompareData,
  searchKeyword,
  sortBy,
  openPreferenceDialog,
  filteredMarketData,
  initialLoading,
  loadError,
  visibleCardCount,
  showMoreCards,
  viewDetail,
  currentSymbol,
  klineInterval,
  klineLoading,
  klineChartOption,
  fundingLoading,
  fundingLatest,
  fundingHistory,
  fundingCount,
  fundingProvenance,
  fundingError,
  loadFundingRateHistory,
  preferenceDialogVisible,
  maxSelectable,
  customSymbolQuote,
  quoteCurrencyOptions,
  customSymbolInput,
  customSymbolAdding,
  addCustomSymbol,
  editingSelectedSymbols,
  availableSymbolOptions,
  preferenceSaving,
  savePreferenceSymbols,
  klineShowSignals,
  klineShowLevels,
  klineSignalCount,
  klineHasLevels
} = useMarketWorkspace()
</script>

<style scoped>
.market-page-actions {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  justify-content: flex-end;
}

.market-page-actions :deep(.realtime-status-bar) {
  margin-bottom: 0;
}

/* PageShell 已统一处理外边距 / 背景 */
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 10px;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.title {
  font-size: 18px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.market-card-container {
  margin-bottom: 20px;
}

.market-data-plane {
  transition:
    filter var(--duration-base) var(--ease-out),
    opacity var(--duration-base) var(--ease-out);
}

.market-data-plane.is-realtime-degraded {
  filter: saturate(0.62);
  opacity: 0.88;
}

.preference-hint {
  margin-bottom: 14px;
  color: var(--color-text-secondary);
  line-height: 1.6;
}

.custom-symbol-form {
  display: flex;
  gap: 10px;
  margin-bottom: 16px;
}

@media (max-width: 768px) {
  .header-right,
  .custom-symbol-form {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
