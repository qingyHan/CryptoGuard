<template>
  <PageShell
    :data-state="arbitrageDataState.state"
    :aria-busy="arbitrageDataState.state === 'loading'"
  >
    <template #title> 套利监控 </template>

    <template #actions>
      <el-button v-if="permissionDenied" :loading="loading" @click="refreshData"
        >重新检查权限</el-button
      >
      <CopilotLaunchButton
        :context="{
          kind: 'ARBITRAGE',
          symbol: appliedQuery.symbol || 'BTC-USDT',
          sourceRoute: '/arbitrage',
          label: `来自套利监控 · ${appliedQuery.symbol || '全市场'}`,
          initialMessage:
            '请结合跨所套利事件、K 线、资金费率和相关预警，评估当前机会与风险，仅提供只读建议。'
        }"
      />
    </template>

    <template #meta>
      <div v-if="!permissionDenied" class="stats-bar">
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
          <div class="stat-subtle">有效机会均值；无成本分解时含估算</div>
        </div>
        <div class="stat-card subtle">
          <div class="stat-label">样本套利频率</div>
          <div class="stat-value">{{ formatFrequency }}</div>
          <div class="stat-subtle">{{ appliedQuery.recentHours }}h 窗口内</div>
        </div>
        <div class="stat-card subtle">
          <div class="stat-label">最近机会</div>
          <div class="stat-value compact">{{ formatTime(summary.latest_detected_at) }}</div>
        </div>
      </div>
    </template>

    <div v-if="loadError && !permissionDenied" class="workspace-load-error" role="alert">
      <el-alert
        :title="
          snapshotUpdatedAt !== null
            ? `刷新失败，保留上次快照（${formatTime(snapshotUpdatedAt)}）；实时事件不代表汇总已更新。${loadError}`
            : loadError
        "
        :type="snapshotUpdatedAt !== null ? 'warning' : 'error'"
        :closable="false"
        show-icon
      />
      <el-button type="primary" plain @click="refreshData">重新加载</el-button>
    </div>

    <LoadErrorPlaceholder v-if="permissionDenied" :data-state="arbitrageDataState" />
    <el-row v-else :gutter="16" class="top-panels">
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

    <el-card v-if="!permissionDenied" class="table-card">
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
            <el-button type="primary" :loading="loading" @click="refreshData">刷新</el-button>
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
        <el-tag v-if="appliedQuery.symbol" closable @close="clearFilter('symbol')">
          {{ appliedQuery.symbol }}
        </el-tag>
        <el-tag
          v-if="appliedQuery.exchange"
          type="success"
          closable
          @close="clearFilter('exchange')"
        >
          {{ appliedQuery.exchange }}
        </el-tag>
        <el-tag
          v-if="appliedQuery.minSpreadPct > 0"
          type="warning"
          closable
          @close="clearFilter('minSpreadPct', 0)"
        >
          >= {{ formatPercent(appliedQuery.minSpreadPct) }}
        </el-tag>
      </div>

      <el-table
        :data="items"
        :scrollbar-tabindex="0"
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
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import { getArbitrageOpportunities } from '@/api/arbitrage'
import { getConnectionStatus, offWebSocketEvent, onWebSocketEvent } from '@/utils/websocket'
import { formatDateTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'
import { createDataState, DATA_STATES, isPermissionError } from '@/utils/dataState'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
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
const permissionDenied = ref(false)
const snapshotUpdatedAt = ref(null)
const arbitrageDataState = computed(() =>
  createDataState({
    state: permissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : loading.value
        ? DATA_STATES.LOADING
        : loadError.value
          ? snapshotUpdatedAt.value !== null
            ? DATA_STATES.STALE
            : DATA_STATES.ERROR
          : items.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
    data: permissionDenied.value ? null : items.value,
    updatedAt: snapshotUpdatedAt.value,
    isStale:
      !permissionDenied.value && snapshotUpdatedAt.value !== null && Boolean(loadError.value),
    errorCode: permissionDenied.value
      ? 'arbitrage_forbidden'
      : loadError.value
        ? 'arbitrage_unavailable'
        : null,
    retryable: !permissionDenied.value && Boolean(loadError.value)
  })
)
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
const appliedQuery = reactive({ ...queryForm })

// 平均净价差仅统计有效值；独立作业沿用显式估算成本，不把缺失值计为零。
const netProfitPct = computed(() => {
  const values = (items.value || []).map(netPctOf).filter((value) => value !== null)
  if (!values.length) return null
  return values.reduce((sum, value) => sum + value, 0) / values.length
})

const netProfitClass = computed(() => {
  const net = netProfitPct.value
  if (net === null) return ''
  if (net > 0.3) return 'highlight'
  if (net > 0) return 'subtle'
  return 'warning'
})

const formatFrequency = computed(() => {
  const count = numOrNull(summary.value.total_alerts)
  if (count === null || !Number.isInteger(count) || count < 0) return '—'
  const hours = appliedQuery.recentHours || 24
  const freq = count / hours
  if (freq >= 1) return `${freq.toFixed(1)} 次/h`
  return `${(freq * 24).toFixed(1)} 次/天`
})

const getNetProfitClass = (row) => {
  const net = netPctOf(row)
  if (net === null) return ''
  if (net > 0.3) return 'profit-high'
  if (net > 0) return 'profit-low'
  return 'profit-negative'
}

const sortByNetProfit = (a, b) => {
  const left = netPctOf(a)
  const right = netPctOf(b)
  if (left === null) return right === null ? 0 : -1
  if (right === null) return 1
  return left - right
}

const hasFilters = computed(() =>
  Boolean(appliedQuery.symbol || appliedQuery.exchange || appliedQuery.minSpreadPct > 0)
)

const buildParams = () => {
  const params = {
    recentHours: appliedQuery.recentHours,
    minSpreadPct: appliedQuery.minSpreadPct,
    limit: 120
  }
  if (appliedQuery.symbol) {
    params.symbol = appliedQuery.symbol
  }
  if (appliedQuery.exchange) {
    params.exchange = appliedQuery.exchange
  }
  if (appliedQuery.minSpreadPct <= 0) {
    delete params.minSpreadPct
  }
  return params
}

const loadData = async (applyDraft = true) => {
  if (disposed) return
  if (applyDraft) Object.assign(appliedQuery, queryForm)
  const params = buildParams()
  const queryKey = JSON.stringify(params)
  if (queryKey !== loadedQueryKey) clearSnapshot()
  loadedQueryKey = queryKey
  const sequence = ++loadSequence
  pendingLiveEvents = []
  loading.value = true
  loadError.value = ''
  try {
    const response = await getArbitrageOpportunities(params)
    if (sequence !== loadSequence) return
    // 兼容旧页面测试替身的 Axios 信封；真实 API 已在边界层返回业务对象。
    const data = response?.data ?? response
    summary.value = data.summary || {}
    topSymbols.value = Array.isArray(data.topSymbols) ? data.topSymbols : []
    topRoutes.value = Array.isArray(data.topRoutes) ? data.topRoutes : []
    sourceBreakdown.value = data.sourceBreakdown || {
      independentJobCount: 0,
      mainlineAlertCount: 0,
      rawEventCount: 0,
      uniqueOpportunityCount: 0,
      independentJobEnabled: false,
      mainlineAlertEnabled: false
    }
    items.value = Array.isArray(data.items) ? data.items : []
    permissionDenied.value = false
    snapshotUpdatedAt.value = Date.now()
    // REST 快照可能早于等待期间收到的事件；按到达顺序重放并沿用业务键去重。
    pendingLiveEvents.forEach(mergeLiveItem)
    fallbackAvailable.value = true
  } catch (error) {
    if (sequence !== loadSequence) return
    fallbackAvailable.value = false
    devError('加载套利工作台失败:', error)
    if (isPermissionError(error)) {
      permissionDenied.value = true
      clearSnapshot()
    }
    if (permissionDenied.value) return
    loadError.value = error?.message || '套利工作台加载失败，请检查服务状态后重试'
    ElMessage.error('加载套利工作台失败')
  } finally {
    if (sequence === loadSequence) {
      pendingLiveEvents = []
      loading.value = false
    }
  }
}

const refreshData = () => loadData(false)
const handleQuery = () => loadData()

const resetQuery = () => {
  queryForm.symbol = ''
  queryForm.exchange = ''
  queryForm.minSpreadPct = 0
  queryForm.recentHours = 24
  loadData()
}

const selectTopSymbol = (symbol) => {
  Object.assign(queryForm, appliedQuery)
  queryForm.symbol = symbol
  return loadData()
}

const clearFilter = (field, value = '') => {
  Object.assign(queryForm, appliedQuery)
  queryForm[field] = value
  return loadData()
}

const formatPercent = (value) => {
  const numeric = numOrNull(value)
  if (numeric === null) return '—'
  return `${numeric.toFixed(2)}%`
}

const formatPrice = (value) => {
  const numeric = numOrNull(value)
  if (numeric === null) return '—'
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
  Object.assign(queryForm, appliedQuery)
  queryForm.exchange = route.low_exchange || ''
  return loadData()
}

const normalizeSpreadPct = (item) => scaleToPct(item?.spread_pct, item?.spreadPct)

const mergeLiveItem = (item) => {
  const normalized = {
    ...item,
    route: `${item.lowExchange || item.low_exchange} -> ${item.highExchange || item.high_exchange}`,
    symbol: item.symbol,
    source_type: item.sourceType || item.source_type || 'independent_job',
    source_label: item.sourceLabel || item.source_label || '独立套利作业',
    detected_at: item.detectedAt || item.detected_at,
    high_exchange: item.highExchange || item.high_exchange,
    high_price: numOrNull(item.highPrice ?? item.high_price),
    low_exchange: item.lowExchange || item.low_exchange,
    low_price: numOrNull(item.lowPrice ?? item.low_price),
    spread_pct: normalizeSpreadPct(item),
    duration_ms: item.durationMs ?? item.duration_ms ?? null,
    exchange_count: item.exchangeCount ?? item.exchange_count ?? null,
    // 成本分解：WS 事件 camelCase → 统一 snake_case；roundTripCost 等为小数比例 → %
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
  if (disposed || permissionDenied.value) return
  wsConnected.value = true
  if (!event?.symbol) {
    return
  }
  const exchangeMatch =
    !appliedQuery.exchange ||
    (event.highExchange ?? event.high_exchange) === appliedQuery.exchange ||
    (event.lowExchange ?? event.low_exchange) === appliedQuery.exchange
  const symbolMatch = !appliedQuery.symbol || event.symbol === appliedQuery.symbol
  const spreadPct = normalizeSpreadPct(event)
  const spreadMatch = spreadPct !== null && spreadPct >= Number(appliedQuery.minSpreadPct || 0)
  if (exchangeMatch && symbolMatch && spreadMatch) {
    if (loading.value) pendingLiveEvents = [...pendingLiveEvents, event].slice(-120)
    mergeLiveItem(event)
  }
}

const handleWsConnect = () => {
  if (disposed) return
  wsConnected.value = true
}

const handleWsDisconnect = () => {
  if (disposed) return
  wsConnected.value = false
}

let refreshTimer = null
let disposed = false
let loadedQueryKey = ''
let loadSequence = 0
let pendingLiveEvents = []

function clearSnapshot() {
  items.value = []
  summary.value = {}
  topSymbols.value = []
  topRoutes.value = []
  sourceBreakdown.value = {}
  liveEventAt.value = 0
  snapshotUpdatedAt.value = null
  pendingLiveEvents = []
}

onMounted(() => {
  loadData()
  onWebSocketEvent('connect', handleWsConnect)
  onWebSocketEvent('disconnect', handleWsDisconnect)
  onWebSocketEvent('arbitrage', handleArbitrageEvent)
  refreshTimer = window.setInterval(() => {
    if (!permissionDenied.value) refreshData()
  }, 60_000)
})

onUnmounted(() => {
  disposed = true
  loadSequence++
  pendingLiveEvents = []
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
