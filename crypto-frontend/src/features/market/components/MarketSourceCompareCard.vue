<template>
  <el-card class="compare-card">
    <template #header>
      <div class="card-header">
        <div class="header-left">
          <span class="title">多源价格对比</span>
          <el-tag size="small" :type="healthTagType">
            {{ healthLabel }}
          </el-tag>
        </div>
        <div class="header-right">
          <el-select
            v-model="selectedSymbol"
            aria-label="数据源对比交易对"
            size="small"
            style="width: 160px"
          >
            <el-option v-for="s in symbolOptions" :key="s" :label="s" :value="s" />
          </el-select>
          <el-button size="small" :loading="loading" @click="$emit('refresh')"> 刷新 </el-button>
        </div>
      </div>
    </template>

    <p v-if="sourceHealth.error" role="status" class="trust-note">{{ sourceHealth.error }}</p>
    <div class="source-selector-row">
      <el-checkbox-group v-model="selectedSourceList" size="small">
        <el-checkbox-button
          v-for="source in sourceOptions"
          :key="source"
          :label="source"
          :value="source"
        >
          <span class="source-dot" :class="{ connected: isSourceConnected(source) }"></span>
          {{ source.toUpperCase() }}
        </el-checkbox-button>
      </el-checkbox-group>
      <span v-if="!dataState || dataState.state === 'success'" class="source-coverage">
        {{ formatDecimal(stats.connectedSourceCount, 0) }}/{{
          formatDecimal(stats.selectedSourceCount, 0)
        }}
        源参与融合 · {{ formatPercent(stats.sourceCoverage) }}
      </span>
    </div>

    <LoadErrorPlaceholder
      :data-state="dataState"
      error="多源价格比较暂不可用，请重试"
      warning-text="正在刷新，当前展示上次查询快照。"
      empty-text="暂无可比较的来源报价"
      @retry="$emit('refresh')"
    >
      <div class="compare-metrics">
        <div class="metric">
          <div class="label">{{ quoteLabel }}</div>
          <div class="value">
            {{ formatCurrency(stats.fusedPrice) }}
          </div>
        </div>
        <div class="metric">
          <div class="label">价差</div>
          <div class="value">
            {{ formatDecimal(stats.spread, 4) }}
            <span v-if="hasFiniteValue(stats.spreadPercent)"
              >({{ formatDecimal(stats.spreadPercent, 2) }}%)</span
            >
          </div>
        </div>
        <div class="metric">
          <div class="label">置信度</div>
          <div class="value">
            {{ formatPercent(stats.confidence) }}
          </div>
        </div>
        <div class="metric">
          <div class="label">时间</div>
          <div class="value">
            {{ displayTimestamp }}
          </div>
        </div>
      </div>

      <p class="trust-note">
        滚动信任仅表示快照评估时的资格；默认因子不代表有效评分，也不是预测概率。
      </p>
      <el-table :scrollbar-tabindex="0" :data="displayRows" size="small" style="width: 100%">
        <el-table-column prop="source" label="来源" width="120">
          <template #default="{ row }">
            <span class="source-name">
              <span class="source-dot" :class="{ connected: row.connected === true }"></span>
              {{ row.sourceLabel || row.source }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="price" label="价格" align="right">
          <template #default="{ row }">
            {{ formatCurrency(row.price) }}
          </template>
        </el-table-column>
        <el-table-column prop="weight" label="权重" align="right">
          <template #default="{ row }">
            {{ formatDecimal(row.weight, 3) }}
          </template>
        </el-table-column>
        <el-table-column label="滚动信任（快照）" min-width="210">
          <template #default="{ row }">
            <div class="trust-cell">
              <span
                >{{ trustLabels[row.trust.status] }} · {{ formatDecimal(row.trust.score, 3) }}</span
              >
              <span v-if="row.trust.status !== 'CURRENT'"
                >降级默认因子：{{ formatDecimal(row.trust.effectiveFactor, 3) }}</span
              >
              <span
                >评估于
                {{ row.trust.evaluatedAt ? formatDateTime(row.trust.evaluatedAt) : '-' }}</span
              >
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="activeSymbols" label="连通" align="right">
          <template #default="{ row }">
            <span v-if="row.connected === true" class="connectivity-cell">
              <span
                >在线 ·
                {{ row.activeSymbols === null ? '数量未知' : `${row.activeSymbols} 个` }}</span
              >
              <el-tag v-if="row.stale" type="warning" size="small" effect="plain">
                心跳延迟
              </el-tag>
            </span>
            <el-tag v-else type="info" size="small" effect="plain">
              {{ row.connected === false ? '离线' : '状态未知' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="diff" label="偏差" align="right">
          <template #default="{ row }">
            {{ formatSignedDecimal(row.diff, 4) }}
          </template>
        </el-table-column>
        <el-table-column prop="diffPct" label="偏差%" align="right">
          <template #default="{ row }">
            {{ formatSignedPercent(row.diffPct) }}
          </template>
        </el-table-column>
      </el-table>
    </LoadErrorPlaceholder>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatPrice, parseFiniteNumber } from '@/utils/formatters'
import { formatDateTime } from '@/utils/datetime'
import { parseRollingTrustSnapshot } from '@/contracts/market'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'

defineOptions({ name: 'MarketSourceCompareCard' })

const props = defineProps({
  dataState: { type: Object, default: null },
  symbol: {
    type: String,
    default: ''
  },
  symbolOptions: {
    type: Array,
    default: () => []
  },
  loading: {
    type: Boolean,
    default: false
  },
  stats: {
    type: Object,
    default: () => ({
      fusedPrice: null,
      spread: null,
      spreadPercent: null,
      confidence: null
    })
  },
  rows: {
    type: Array,
    default: () => []
  },
  displayTimestamp: {
    type: String,
    default: ''
  },
  selectedSources: {
    type: Array,
    default: () => []
  },
  sourceOptions: {
    type: Array,
    default: () => ['okx', 'binance', 'bybit']
  },
  sourceHealth: {
    type: Object,
    default: () => ({})
  }
})

const emit = defineEmits(['update:symbol', 'update:selectedSources', 'refresh'])
const quoteLabel = computed(
  () =>
    ({
      FUSED_SNAPSHOT: '融合快照价',
      SOURCE_SNAPSHOT: '单源快照价',
      HISTORICAL_KLINE: '历史 K 线价'
    })[props.stats.quoteOrigin] || '报价（来源未知）'
)
const trustLabels = {
  CURRENT: '快照时有效',
  MISSING: '评分缺失',
  INVALID: '评分无效',
  FUTURE: '评分时间超前',
  STALE: '评估时已过期',
  ERROR: '评分读取失败',
  UNKNOWN: '资格未知'
}
const displayRows = computed(() =>
  props.rows.map((row) => ({
    ...row,
    ...sourceConnectivity(row.source),
    trust: parseRollingTrustSnapshot(row.rollingTrust)
  }))
)

const selectedSymbol = computed({
  get: () => props.symbol,
  set: (value) => emit('update:symbol', value)
})

const selectedSourceList = computed({
  get: () => (props.selectedSources.length > 0 ? props.selectedSources : props.sourceOptions),
  set: (value) => emit('update:selectedSources', value)
})

const healthLabel = computed(() => {
  const status = String(props.sourceHealth?.status || 'STARTING').toUpperCase()
  if (status === 'HEALTHY') return 'Sources Healthy'
  if (status === 'DEGRADED') return 'Sources Degraded'
  if (status === 'UNKNOWN') return 'Sources Unknown'
  return 'Sources Starting'
})

const healthTagType = computed(() => {
  const status = String(props.sourceHealth?.status || '').toUpperCase()
  if (status === 'HEALTHY') return 'success'
  if (status === 'DEGRADED') return 'warning'
  if (status === 'UNKNOWN') return 'danger'
  return 'info'
})

// 连通证据与价格快照独立；直接读取响应式健康状态，避免异步请求完成顺序影响展示。
const sourceConnectivity = (source) => {
  const key = String(source || '').toLowerCase()
  const detail =
    props.sourceHealth?.status === 'UNKNOWN' || props.sourceHealth?.available === false
      ? null
      : props.sourceHealth?.connectivity?.[key]
  const connected = typeof detail?.connected === 'boolean' ? detail.connected : null
  const count = detail?.activeSymbols
  return {
    connected,
    activeSymbols: Number.isInteger(count) && count >= 0 ? count : null,
    stale: detail?.stale === true
  }
}
const isSourceConnected = (source) => sourceConnectivity(source).connected === true

const toFiniteNumber = parseFiniteNumber

const hasFiniteValue = (value) => toFiniteNumber(value) !== null

const formatCurrency = (value) => {
  const numeric = toFiniteNumber(value)
  return numeric !== null && numeric > 0 ? `$ ${formatPrice(numeric)}` : '-'
}

const formatDecimal = (value, digits = 2) => {
  const numeric = toFiniteNumber(value)
  return numeric !== null ? numeric.toFixed(digits) : '-'
}

const formatPercent = (value) => {
  const numeric = toFiniteNumber(value)
  return numeric !== null ? `${(numeric * 100).toFixed(1)}%` : '-'
}

const formatSignedDecimal = (value, digits = 2) => {
  const numeric = toFiniteNumber(value)
  if (numeric === null) return '-'
  return `${numeric >= 0 ? '+' : ''}${numeric.toFixed(digits)}`
}

const formatSignedPercent = (value) => {
  const numeric = toFiniteNumber(value)
  if (numeric === null) return '-'
  return `${numeric >= 0 ? '+' : ''}${numeric.toFixed(2)}%`
}
</script>

<style scoped>
.compare-card {
  margin-bottom: 20px;
  border-radius: var(--radius-xl);
  box-shadow: var(--shadow-xs);
}

.trust-note,
.trust-cell {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.trust-cell {
  display: flex;
  flex-direction: column;
  font-variant-numeric: tabular-nums;
}

.compare-metrics {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  margin-bottom: 12px;
}

.source-selector-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.source-coverage {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.source-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.connectivity-cell {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
}

.source-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--color-text-disabled);
  display: inline-block;
}

.source-dot.connected {
  background: var(--color-success);
}

.compare-metrics .metric {
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 10px 12px;
  text-align: center;
}

.compare-metrics .label {
  font-size: 11px;
  color: var(--color-text-secondary);
  margin-bottom: 6px;
}

.compare-metrics .value {
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

.compare-metrics .metric:last-child .value {
  font-size: 13px;
}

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

.header-left .title {
  font-size: 16px;
  font-weight: bold;
}

.header-right {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
}

@media (max-width: 768px) {
  .compare-metrics {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
