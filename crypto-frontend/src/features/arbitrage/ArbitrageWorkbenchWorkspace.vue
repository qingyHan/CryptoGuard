<template>
  <PageShell>
    <template #title> 套利监控 </template>

    <template #actions>
      <CopilotLaunchButton
        :context="{
          kind: 'ARBITRAGE',
          symbol: queryForm.symbol || 'BTC-USDT',
          sourceRoute: '/arbitrage',
          label: `来自套利监控 · ${queryForm.symbol || '全市场'}`,
          initialMessage:
            '请结合跨所套利事件、K 线、资金费率和相关预警，评估当前机会与风险，仅提供只读建议。'
        }"
      />
    </template>

    <template #meta>
      <div class="stats-bar">
        <RealtimeStatusCard
          class="stat-card realtime-link-card"
          :active="wsConnected"
          :connected="fallbackAvailable"
          variant="card"
          compact
        />
        <div class="stat-card">
          <div class="stat-label">24h 唯一机会</div>
          <div class="stat-value">
            {{ formatCount(summary.alerts_last_24h ?? summary.total_alerts) }}
          </div>
        </div>
        <div class="stat-card highlight">
          <div class="stat-label">平均价差</div>
          <div class="stat-value">{{ formatPercent(summary.avg_spread_pct) }}</div>
        </div>
        <div class="stat-card warning">
          <div class="stat-label">最大价差</div>
          <div class="stat-value">{{ formatPercent(summary.max_spread_pct) }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">活跃交易对</div>
          <div class="stat-value">{{ formatCount(summary.active_symbols) }}</div>
        </div>
        <div class="stat-card" :class="netProfitClass">
          <div class="stat-label">平均净价差</div>
          <div class="stat-value">{{ formatPercent(netProfitPct) }}</div>
          <div class="stat-subtle">逐机会扣除真实往返成本后均值</div>
        </div>
        <div class="stat-card subtle">
          <div class="stat-label">套利频率</div>
          <div class="stat-value">{{ formatFrequency }}</div>
          <div class="stat-subtle">{{ queryForm.recentHours }}h 窗口内</div>
        </div>
        <div class="stat-card subtle">
          <div class="stat-label">最近机会</div>
          <div class="stat-value compact">{{ formatTime(summary.latest_detected_at) }}</div>
        </div>
      </div>
    </template>

    <div v-if="loadError" class="workspace-load-error" role="alert">
      <el-alert :title="loadError" type="error" :closable="false" show-icon />
      <el-button type="primary" plain @click="loadData">重新加载</el-button>
    </div>

    <el-row :gutter="16" class="top-panels">
      <el-col :xs="24" :lg="12">
        <el-card class="panel-card">
          <template #header>
            <div class="panel-header">
              <span>活跃套利路线</span>
              <span class="panel-hint">按出现频次与最大价差排序</span>
            </div>
          </template>
          <div v-if="topRoutes.length === 0" class="empty-state">最近窗口内暂无独立套利机会</div>
          <div v-else class="route-list">
            <button
              v-for="route in topRoutes"
              :key="route.route"
              class="route-chip"
              type="button"
              @click="applyRoute(route)"
            >
              <span class="route-name">{{ route.route }}</span>
              <span class="route-meta">均值 {{ formatPercent(route.avg_spread_pct) }}</span>
              <span class="route-meta strong">峰值 {{ formatPercent(route.max_spread_pct) }}</span>
            </button>
          </div>
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="12">
        <el-card class="panel-card">
          <template #header>
            <div class="panel-header">
              <span>活跃交易对</span>
              <span class="panel-hint">点击可切换筛选</span>
            </div>
          </template>
          <div v-if="topSymbols.length === 0" class="empty-state">当前没有活跃交易对</div>
          <div v-else class="symbol-list">
            <button
              v-for="item in topSymbols"
              :key="item.symbol"
              class="symbol-chip"
              type="button"
              @click="selectTopSymbol(item.symbol)"
            >
              <strong>{{ item.symbol }}</strong>
              <span>{{ item.alert_count }} 次</span>
              <span>{{ formatPercent(item.max_spread_pct) }}</span>
            </button>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-card class="table-card">
      <template #header>
        <div class="panel-header">
          <span>套利机会工作台</span>
          <div class="header-actions">
            <div class="source-health" aria-label="套利数据来源状态">
              <el-tag
                size="small"
                :type="sourceBreakdown.independentJobEnabled ? 'success' : 'info'"
              >
                独立作业 {{ formatCount(sourceBreakdown.independentJobCount) }}
              </el-tag>
              <el-tag
                size="small"
                :type="sourceBreakdown.mainlineAlertEnabled ? 'success' : 'info'"
              >
                主链预警 {{ formatCount(sourceBreakdown.mainlineAlertCount) }}
              </el-tag>
            </div>
            <span class="panel-hint"
              >最近实时事件：{{ liveEventAt ? formatTime(liveEventAt) : '暂无' }}</span
            >
            <el-button type="primary" :loading="loading" @click="loadData">刷新</el-button>
          </div>
        </div>
      </template>

      <el-form :inline="true" :model="queryForm" class="filter-form">
        <el-form-item label="交易对">
          <SymbolSelector v-model="queryForm.symbol" width="150px" clearable placeholder="全部" />
        </el-form-item>
        <el-form-item label="交易所">
          <el-select
            v-model="queryForm.exchange"
            aria-label="交易所"
            clearable
            placeholder="全部"
            style="width: 130px"
          >
            <el-option label="Binance" value="Binance" />
            <el-option label="OKX" value="OKX" />
            <el-option label="Bybit" value="Bybit" />
          </el-select>
        </el-form-item>
        <el-form-item label="最小价差(%)">
          <el-input-number
            v-model="queryForm.minSpreadPct"
            aria-label="最小价差百分比"
            :min="0"
            :max="10"
            :step="0.05"
            :precision="2"
            style="width: 140px"
          />
        </el-form-item>
        <el-form-item label="时间窗口">
          <el-select v-model="queryForm.recentHours" aria-label="时间窗口" style="width: 120px">
            <el-option label="6 小时" :value="6" />
            <el-option label="24 小时" :value="24" />
            <el-option label="72 小时" :value="72" />
            <el-option label="168 小时" :value="168" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="handleQuery">查询</el-button>
          <el-button @click="resetQuery">重置</el-button>
        </el-form-item>
      </el-form>

      <div v-if="hasFilters" class="active-filters">
        <span class="filter-label">当前筛选</span>
        <el-tag v-if="queryForm.symbol" closable @close="clearFilter('symbol')">
          {{ queryForm.symbol }}
        </el-tag>
        <el-tag v-if="queryForm.exchange" type="success" closable @close="clearFilter('exchange')">
          {{ queryForm.exchange }}
        </el-tag>
        <el-tag
          v-if="queryForm.minSpreadPct > 0"
          type="warning"
          closable
          @close="clearFilter('minSpreadPct', 0)"
        >
          >= {{ formatPercent(queryForm.minSpreadPct) }}
        </el-tag>
      </div>

      <el-table
        :data="items"
        v-loading="loading"
        :empty-text="
          hasFilters ? '当前筛选条件没有匹配的套利机会' : '最近窗口内暂无可展示的套利机会'
        "
        style="width: 100%"
      >
        <el-table-column prop="symbol" label="交易对" width="120">
          <template #default="{ row }">
            <el-tag>{{ row.symbol }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="source_label" label="来源" width="150">
          <template #default="{ row }">
            <el-tag :type="row.source_type === 'mainline_alert' ? 'success' : 'warning'">
              {{ row.source_label || '未知来源' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="route" label="套利路线" width="180" />
        <el-table-column label="成本分解" min-width="240">
          <template #default="{ row }">
            <div v-if="hasCostBreakdown(row)" class="cost-waterfall">
              <span class="wf-gross">毛 {{ formatPercent(grossPctOf(row)) }}</span>
              <span class="wf-op">−</span>
              <span class="wf-cost" :title="costTooltip(row)"
                >成本 {{ formatPercent(costPctOf(row)) }}</span
              >
              <span class="wf-op">=</span>
              <span class="wf-net" :class="getNetProfitClass(row)"
                >净 {{ formatPercent(netPctOf(row)) }}</span
              >
            </div>
            <div
              v-else
              class="cost-waterfall is-estimated"
              title="该来源无真实成本分解，成本为估算值"
            >
              <span class="wf-net" :class="getNetProfitClass(row)"
                >净 {{ formatPercent(netPctOf(row)) }}</span
              >
              <span class="wf-tag">估算</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column
          label="净价差"
          width="110"
          align="right"
          sortable
          :sort-method="sortByNetProfit"
        >
          <template #default="{ row }">
            <span :class="getNetProfitClass(row)">{{ formatPercent(netPctOf(row)) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="置信度" width="100" align="right">
          <template #default="{ row }">
            <span v-if="confidenceOf(row) !== null"
              >{{ (confidenceOf(row) * 100).toFixed(0) }}%</span
            >
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column prop="duration_ms" label="持续时间" width="110" align="right">
          <template #default="{ row }">
            {{ formatDuration(row.duration_ms) }}
          </template>
        </el-table-column>
        <el-table-column label="高价腿" min-width="170">
          <template #default="{ row }">
            <div class="price-leg">
              <strong>{{ row.high_exchange }}</strong>
              <span>${{ formatPrice(row.high_price) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="低价腿" min-width="170">
          <template #default="{ row }">
            <div class="price-leg">
              <strong>{{ row.low_exchange }}</strong>
              <span>${{ formatPrice(row.low_price) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="exchange_count" label="参与交易所" width="110" align="right">
          <template #default="{ row }">
            {{ formatExchangeCount(row.exchange_count) }}
          </template>
        </el-table-column>
        <el-table-column prop="detected_at" label="检测时间" width="180">
          <template #default="{ row }">
            {{ formatTime(row.detected_at) }}
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </PageShell>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { PageShell } from '@/components/layout'
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import { getArbitrageOpportunities } from '@/api/arbitrage'
import { getConnectionStatus, offWebSocketEvent, onWebSocketEvent } from '@/utils/websocket'
import { formatDateTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'
import {
  numOrNull,
  grossPctOf,
  costPctOf,
  netPctOf,
  confidenceOf,
  hasCostBreakdown,
  costTooltip,
  pctOrNull,
  scaleToPct
} from './arbitrageCost'

const loading = ref(false)
const loadError = ref('')
const items = ref([])
const topSymbols = ref([])
const topRoutes = ref([])
const summary = ref({})
const sourceBreakdown = ref({
  independentJobCount: 0,
  mainlineAlertCount: 0,
  rawEventCount: 0,
  uniqueOpportunityCount: 0,
  independentJobEnabled: false,
  mainlineAlertEnabled: false
})
const liveEventAt = ref(0)
const wsConnected = ref(getConnectionStatus())
const fallbackAvailable = ref(false)

const queryForm = reactive({
  symbol: '',
  exchange: '',
  minSpreadPct: 0,
  recentHours: 24
})

// 平均净价差：逐行取真实净价差后求均值（避免对汇总值再减一次费率的双重扣减）
const netProfitPct = computed(() => {
  const rows = items.value || []
  if (!rows.length) return 0
  const sum = rows.reduce((acc, row) => acc + netPctOf(row), 0)
  return sum / rows.length
})

const netProfitClass = computed(() => {
  const net = netProfitPct.value
  if (net > 0.3) return 'highlight'
  if (net > 0) return 'subtle'
  return 'warning'
})

const formatFrequency = computed(() => {
  const count = Number(summary.value.alerts_last_24h ?? summary.value.total_alerts ?? 0)
  const hours = queryForm.recentHours || 24
  const freq = count / hours
  if (freq >= 1) return `${freq.toFixed(1)} 次/h`
  return `${(freq * 24).toFixed(1)} 次/天`
})

const getNetProfitClass = (row) => {
  const net = netPctOf(row)
  if (net > 0.3) return 'profit-high'
  if (net > 0) return 'profit-low'
  return 'profit-negative'
}

const sortByNetProfit = (a, b) => {
  return netPctOf(a) - netPctOf(b)
}

const hasFilters = computed(() =>
  Boolean(queryForm.symbol || queryForm.exchange || queryForm.minSpreadPct > 0)
)

const buildParams = () => {
  const params = {
    recentHours: queryForm.recentHours,
    minSpreadPct: queryForm.minSpreadPct,
    limit: 120
  }
  if (queryForm.symbol) {
    params.symbol = queryForm.symbol
  }
  if (queryForm.exchange) {
    params.exchange = queryForm.exchange
  }
  if (queryForm.minSpreadPct <= 0) {
    delete params.minSpreadPct
  }
  return params
}

const loadData = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const res = await getArbitrageOpportunities(buildParams())
    const data = res?.data || {}
    summary.value = data.summary || {}
    topSymbols.value = data.topSymbols || []
    topRoutes.value = data.topRoutes || []
    sourceBreakdown.value = data.sourceBreakdown || {
      independentJobCount: 0,
      mainlineAlertCount: 0,
      rawEventCount: 0,
      uniqueOpportunityCount: 0,
      independentJobEnabled: false,
      mainlineAlertEnabled: false
    }
    items.value = Array.isArray(data.items) ? data.items : []
    fallbackAvailable.value = true
  } catch (error) {
    fallbackAvailable.value = false
    devError('加载套利工作台失败:', error)
    loadError.value = error?.message || '套利工作台加载失败，请检查服务状态后重试'
    ElMessage.error('加载套利工作台失败')
  } finally {
    loading.value = false
  }
}

const handleQuery = () => {
  loadData()
}

const resetQuery = () => {
  queryForm.symbol = ''
  queryForm.exchange = ''
  queryForm.minSpreadPct = 0
  queryForm.recentHours = 24
  loadData()
}

const selectTopSymbol = (symbol) => {
  queryForm.symbol = symbol
  loadData()
}

const clearFilter = (field, value = '') => {
  queryForm[field] = value
  loadData()
}

const formatPercent = (value) => {
  const numeric = Number(value || 0)
  return `${numeric.toFixed(2)}%`
}

const formatPrice = (value) => {
  const numeric = Number(value || 0)
  return numeric.toLocaleString('en-US', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 6
  })
}

const formatCount = (value) => Number(value || 0).toLocaleString('zh-CN')

const formatDuration = (value) => {
  if (value === null || value === undefined || value === '') {
    return '未知'
  }
  const ms = Number(value || 0)
  if (ms < 1000) {
    return `${ms}ms`
  }
  return `${(ms / 1000).toFixed(ms >= 10_000 ? 0 : 1)}s`
}

const formatExchangeCount = (value) => {
  if (value === null || value === undefined || value === '') {
    return '未知'
  }
  return `${Number(value || 0)} 所`
}

const formatTime = (value) => formatDateTime(value, { fallback: '-' })

const applyRoute = (route) => {
  queryForm.exchange = route.low_exchange || ''
  loadData()
}

const normalizeSpreadPct = (item) => {
  if (item?.spread_pct !== undefined && item?.spread_pct !== null && item?.spread_pct !== '') {
    return Number(item.spread_pct || 0)
  }
  return Number(item?.spreadPct || 0) * 100
}

const mergeLiveItem = (item) => {
  const normalized = {
    ...item,
    route: `${item.lowExchange || item.low_exchange} -> ${item.highExchange || item.high_exchange}`,
    symbol: item.symbol,
    source_type: item.sourceType || item.source_type || 'independent_job',
    source_label: item.sourceLabel || item.source_label || '独立套利作业',
    detected_at: item.detectedAt || item.detected_at,
    high_exchange: item.highExchange || item.high_exchange,
    high_price: item.highPrice || item.high_price,
    low_exchange: item.lowExchange || item.low_exchange,
    low_price: item.lowPrice || item.low_price,
    spread_pct: normalizeSpreadPct(item),
    duration_ms: item.durationMs ?? item.duration_ms ?? null,
    exchange_count: item.exchangeCount ?? item.exchange_count ?? null,
    // [P1-1] 成本分解：WS 事件 camelCase → 统一 snake_case；roundTripCost 等为小数比例 → %
    net_spread_pct: pctOrNull(item.net_spread_pct ?? item.netSpreadPct),
    gross_spread_pct: pctOrNull(item.gross_spread_pct ?? item.grossSpreadPct),
    round_trip_cost_pct: scaleToPct(item.round_trip_cost_pct, item.roundTripCost),
    buy_leg_fee_pct: scaleToPct(item.buy_leg_fee_pct, item.buyLegFee),
    sell_leg_fee_pct: scaleToPct(item.sell_leg_fee_pct, item.sellLegFee),
    slippage_buffer_pct: scaleToPct(item.slippage_buffer_pct, item.slippageBuffer),
    confidence: numOrNull(item.confidence)
  }
  const eventKey = `${normalized.symbol}:${normalized.detected_at}:${normalized.route}`
  const deduped = items.value.filter(
    (existing) => `${existing.symbol}:${existing.detected_at}:${existing.route}` !== eventKey
  )
  items.value = [normalized, ...deduped].slice(0, 120)
  liveEventAt.value = normalized.detected_at
}

const handleArbitrageEvent = (event) => {
  wsConnected.value = true
  if (!event?.symbol) {
    return
  }
  const exchangeMatch =
    !queryForm.exchange ||
    event.highExchange === queryForm.exchange ||
    event.lowExchange === queryForm.exchange
  const symbolMatch = !queryForm.symbol || event.symbol === queryForm.symbol
  const spreadPct = normalizeSpreadPct(event)
  const spreadMatch = spreadPct >= Number(queryForm.minSpreadPct || 0)
  if (exchangeMatch && symbolMatch && spreadMatch) {
    mergeLiveItem(event)
  }
}

const handleWsConnect = () => {
  wsConnected.value = true
}

const handleWsDisconnect = () => {
  wsConnected.value = false
}

let refreshTimer = null

onMounted(() => {
  loadData()
  onWebSocketEvent('connect', handleWsConnect)
  onWebSocketEvent('disconnect', handleWsDisconnect)
  onWebSocketEvent('arbitrage', handleArbitrageEvent)
  refreshTimer = window.setInterval(loadData, 60_000)
})

onUnmounted(() => {
  offWebSocketEvent('connect', handleWsConnect)
  offWebSocketEvent('disconnect', handleWsDisconnect)
  offWebSocketEvent('arbitrage', handleArbitrageEvent)
  if (refreshTimer) {
    window.clearInterval(refreshTimer)
  }
})
</script>

<style scoped lang="scss">
/* PageShell 统一外边距；stats-bar 改为与全站 StatBar 一致的克制白底卡片 */
.stats-bar {
  display: grid;
  grid-template-columns: repeat(8, minmax(0, 1fr));
  gap: var(--space-3);
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
  padding: var(--space-4);
  border-radius: var(--radius-lg);
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  box-shadow: var(--shadow-xs);
}

.stat-card.realtime-link-card {
  flex-direction: row;
  align-items: center;
}

.stat-card.highlight {
  background: var(--color-warning-bg);
  border-color: color-mix(in srgb, var(--color-warning) 28%, var(--color-border-light));
}

.stat-card.warning {
  background: var(--color-danger-bg);
  border-color: color-mix(in srgb, var(--color-danger) 24%, var(--color-border-light));
}

.stat-card.subtle {
  background: var(--color-bg-elevated);
}

.stat-label {
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
  white-space: nowrap;
}

.stat-value {
  margin-top: 4px;
  font-size: var(--text-xl);
  font-weight: var(--font-weight-bold);
  color: var(--color-text-primary);
  white-space: nowrap;
}

.stat-value.compact {
  font-size: var(--text-base);
  line-height: 1.35;
  white-space: normal;
  overflow-wrap: anywhere;
}

.stat-subtle {
  margin-top: 4px;
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
  white-space: nowrap;
}

@media (max-width: 1280px) {
  .stats-bar {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .stats-bar {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .stats-bar {
    grid-template-columns: 1fr;
  }
}

.top-panels {
  margin-bottom: 18px;
}

.panel-card {
  height: 100%;
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.panel-hint {
  font-size: var(--text-xs);
  color: var(--color-text-tertiary);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.source-health {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.route-list,
.symbol-list {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.route-chip,
.symbol-chip {
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-lg);
  background: var(--color-bg-card);
  padding: 12px 14px;
  cursor: pointer;
  text-align: left;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out);
}

.route-chip:hover,
.symbol-chip:hover {
  border-color: var(--color-border-focus);
  background: var(--color-bg-hover);
}

.route-name,
.route-meta,
.symbol-chip span,
.symbol-chip strong {
  display: block;
}

.route-name,
.symbol-chip strong {
  color: var(--color-text-primary);
  font-weight: var(--font-weight-bold);
}

.route-meta,
.symbol-chip span {
  margin-top: 4px;
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
}

.route-meta.strong {
  color: var(--color-warning-hover);
}

.table-card {
  margin-bottom: 12px;
}

.filter-form {
  margin-bottom: 18px;
  padding: 14px 16px 2px;
  background: var(--color-bg-elevated);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
}

.active-filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.filter-label {
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
}

.spread-value {
  color: var(--color-warning-hover);
  font-weight: 700;
}

.price-leg {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.price-leg strong {
  color: var(--color-text-primary);
}

.price-leg span {
  color: var(--color-text-secondary);
  font-size: var(--text-xs);
}

.empty-state {
  color: var(--color-text-tertiary);
  font-size: var(--text-sm);
  padding: 6px 0;
}

.workspace-load-error {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-4);

  :deep(.el-alert) {
    flex: 1;
  }
}

.profit-high {
  color: var(--color-up);
  font-weight: var(--font-weight-bold);
}

.profit-low {
  color: var(--color-warning-hover);
  font-weight: var(--font-weight-semibold);
}

.profit-negative {
  color: var(--color-text-tertiary);
  font-weight: var(--font-weight-normal);
}

.cost-waterfall {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: var(--text-sm);
  font-variant-numeric: tabular-nums;
}

.cost-waterfall .wf-gross {
  color: var(--color-info-hover);
  font-weight: var(--font-weight-semibold);
}

.cost-waterfall .wf-cost {
  color: var(--color-warning-hover);
  cursor: help;
  border-bottom: 1px dashed var(--color-warning);
}

.cost-waterfall .wf-op {
  color: var(--color-text-tertiary);
}

.cost-waterfall .wf-net {
  font-weight: var(--font-weight-bold);
}

.cost-waterfall.is-estimated .wf-tag {
  font-size: var(--text-xs);
  color: var(--color-text-tertiary);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-sm);
  padding: 0 4px;
}

.muted {
  color: var(--color-text-disabled);
}

@media (max-width: 768px) {
  .arbitrage-view {
    padding: 12px;
  }

  .panel-header,
  .header-actions {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>
