<template>
  <PageShell>
    <template #title>
      <span class="page-title-with-status">
        <span>套利监控</span>
        <span
          class="title-live-indicator"
          :class="{ 'is-live': wsConnected }"
          :aria-label="wsConnected ? '实时链路: LIVE' : '实时链路: OFFLINE'"
        >
          <span class="title-live-dot" />
          <span>{{ wsConnected ? 'LIVE' : 'OFFLINE' }}</span>
        </span>
      </span>
    </template>

    <template #meta>
      <div class="stats-bar">
        <div class="stat-card">
          <div class="stat-label">24h 唯一机会</div>
          <div class="stat-value">{{ formatCount(summary.alerts_last_24h ?? summary.total_alerts) }}</div>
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
          <div class="stat-label">估算净利润</div>
          <div class="stat-value">{{ formatPercent(netProfitPct) }}</div>
          <div class="stat-subtle">均价差 {{ formatPercent(summary.avg_spread_pct) }} − 费率 {{ formatPercent(FEE_RATE_PCT) }}</div>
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
              @click="queryForm.symbol = item.symbol; handleQuery()"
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
            <span class="panel-hint">最近实时事件：{{ liveEventAt ? formatTime(liveEventAt) : '暂无' }}</span>
            <el-button type="primary" :loading="loading" @click="loadData">刷新</el-button>
          </div>
        </div>
      </template>

      <el-form :inline="true" :model="queryForm" class="filter-form">
        <el-form-item label="交易对">
          <SymbolSelector v-model="queryForm.symbol" width="150px" clearable placeholder="全部" />
        </el-form-item>
        <el-form-item label="交易所">
          <el-select v-model="queryForm.exchange" clearable placeholder="全部" style="width: 130px">
            <el-option label="Binance" value="Binance" />
            <el-option label="OKX" value="OKX" />
            <el-option label="Bybit" value="Bybit" />
          </el-select>
        </el-form-item>
        <el-form-item label="最小价差(%)">
          <el-input-number
            v-model="queryForm.minSpreadPct"
            :min="0"
            :max="10"
            :step="0.05"
            :precision="2"
            style="width: 140px"
          />
        </el-form-item>
        <el-form-item label="时间窗口">
          <el-select v-model="queryForm.recentHours" style="width: 120px">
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
        <el-tag v-if="queryForm.symbol" closable @close="queryForm.symbol = ''; handleQuery()">
          {{ queryForm.symbol }}
        </el-tag>
        <el-tag v-if="queryForm.exchange" type="success" closable @close="queryForm.exchange = ''; handleQuery()">
          {{ queryForm.exchange }}
        </el-tag>
        <el-tag v-if="queryForm.minSpreadPct > 0" type="warning" closable @close="queryForm.minSpreadPct = 0; handleQuery()">
          >= {{ formatPercent(queryForm.minSpreadPct) }}
        </el-tag>
      </div>

      <el-table :data="items" stripe v-loading="loading" style="width: 100%">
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
        <el-table-column prop="spread_pct" label="名义价差" width="120" sortable>
          <template #default="{ row }">
            <span class="spread-value">{{ formatPercent(row.spread_pct) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="净利润" width="120" sortable :sort-method="sortByNetProfit">
          <template #default="{ row }">
            <span :class="getNetProfitClass(row.spread_pct)">
              {{ formatPercent(calcNetProfit(row.spread_pct)) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="duration_ms" label="持续时间" width="110">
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
        <el-table-column prop="exchange_count" label="参与交易所" width="110">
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
import SymbolSelector from '@/components/SymbolSelector.vue'
import { getArbitrageOpportunities } from '@/api/arbitrage'
import { getConnectionStatus, offWebSocketEvent, onWebSocketEvent } from '@/utils/websocket'
import { formatDateTime } from '@/utils/datetime'

const loading = ref(false)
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

const FEE_RATE_PCT = 0.20 // 双边手续费估算 (Binance/OKX Maker+Taker ~0.1%*2)

const queryForm = reactive({
  symbol: '',
  exchange: '',
  minSpreadPct: 0,
  recentHours: 24
})

// 净利润 = 名义价差 - 双边手续费
const calcNetProfit = (spreadPct) => {
  return Math.max(0, Number(spreadPct || 0) - FEE_RATE_PCT)
}

const netProfitPct = computed(() => calcNetProfit(summary.value.avg_spread_pct))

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

const getNetProfitClass = (spreadPct) => {
  const net = calcNetProfit(spreadPct)
  if (net > 0.3) return 'profit-high'
  if (net > 0) return 'profit-low'
  return 'profit-negative'
}

const sortByNetProfit = (a, b) => {
  return calcNetProfit(a.spread_pct) - calcNetProfit(b.spread_pct)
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
  } catch (error) {
    console.error('加载套利工作台失败:', error)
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

const sourceStatus = (enabled) => enabled ? '(启用)' : '(关闭)'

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
    exchange_count: item.exchangeCount ?? item.exchange_count ?? null
  }
  const eventKey = `${normalized.symbol}:${normalized.detected_at}:${normalized.route}`
  const deduped = items.value.filter(existing =>
    `${existing.symbol}:${existing.detected_at}:${existing.route}` !== eventKey
  )
  items.value = [normalized, ...deduped].slice(0, 120)
  liveEventAt.value = normalized.detected_at
}

const handleArbitrageEvent = (event) => {
  wsConnected.value = true
  if (!event?.symbol) {
    return
  }
  const exchangeMatch = !queryForm.exchange
    || event.highExchange === queryForm.exchange
    || event.lowExchange === queryForm.exchange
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
.page-title-with-status {
  display: inline-flex;
  align-items: center;
  gap: 16px;
  min-width: 0;
}

.title-live-indicator {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex: 0 0 auto;
  transform: translateY(2px);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: var(--font-weight-bold);
  letter-spacing: 0.08em;
  color: #64748b;
  line-height: 1;
}

.title-live-indicator.is-live {
  color: #059669;
}

.title-live-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: #94a3b8;
  box-shadow: 0 0 0 4px rgba(148, 163, 184, 0.14);
}

.title-live-indicator.is-live .title-live-dot {
  background: #10b981;
  box-shadow: 0 0 0 4px rgba(16, 185, 129, 0.16);
}

.stats-bar {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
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

.stat-card.highlight {
  background: linear-gradient(135deg, #fefce8, #fef3c7);
}

.stat-card.warning {
  background: linear-gradient(135deg, #fff7ed, #fed7aa);
}

.stat-card.subtle {
  background: linear-gradient(135deg, #f8fafc, #eef2ff);
}

.stat-label {
  font-size: 12px;
  color: #64748b;
  white-space: nowrap;
}

.stat-value {
  margin-top: 4px;
  font-size: 22px;
  font-weight: 700;
  color: #1e293b;
  white-space: nowrap;
}

.stat-value.compact {
  font-size: 14px;
  line-height: 1.35;
  white-space: normal;
  overflow-wrap: anywhere;
}

.stat-subtle {
  margin-top: 4px;
  font-size: 11px;
  color: #64748b;
  white-space: nowrap;
}

@media (max-width: 1280px) {
  .stats-bar {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .page-title-with-status {
    align-items: flex-end;
    gap: 12px;
  }

  .stats-bar {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 520px) {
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
  font-size: 12px;
  color: #94a3b8;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.route-list,
.symbol-list {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.route-chip,
.symbol-chip {
  border: 1px solid #dbe7f5;
  border-radius: 12px;
  background: #f8fbff;
  padding: 12px 14px;
  cursor: pointer;
  text-align: left;
  transition: all 0.2s ease;
}

.route-chip:hover,
.symbol-chip:hover {
  border-color: #93c5fd;
  transform: translateY(-1px);
  box-shadow: 0 6px 18px rgba(59, 130, 246, 0.12);
}

.route-name,
.route-meta,
.symbol-chip span,
.symbol-chip strong {
  display: block;
}

.route-name,
.symbol-chip strong {
  color: #1e293b;
  font-weight: 700;
}

.route-meta,
.symbol-chip span {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
}

.route-meta.strong {
  color: #b45309;
}

.table-card {
  margin-bottom: 12px;
}

.filter-form {
  margin-bottom: 18px;
  padding: 14px 16px 2px;
  background: #f8fafc;
  border-radius: 12px;
}

.active-filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.filter-label {
  font-size: 12px;
  color: #64748b;
}

.spread-value {
  color: #b45309;
  font-weight: 700;
}

.price-leg {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.price-leg strong {
  color: #1e293b;
}

.price-leg span {
  color: #64748b;
  font-size: 12px;
}

.empty-state {
  color: #94a3b8;
  font-size: 13px;
  padding: 6px 0;
}

.profit-high {
  color: #16a34a;
  font-weight: 700;
}

.profit-low {
  color: #b45309;
  font-weight: 600;
}

.profit-negative {
  color: #94a3b8;
  font-weight: 400;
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
