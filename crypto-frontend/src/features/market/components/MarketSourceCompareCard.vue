<template>
  <el-card class="compare-card">
    <template #header>
      <div class="card-header">
        <div class="header-left">
          <span class="title">多源价格对比</span>
          <el-tag
            size="small"
            :type="healthTagType"
          >
            {{ healthLabel }}
          </el-tag>
        </div>
        <div class="header-right">
          <el-select
            v-model="selectedSymbol"
            size="small"
            style="width: 160px"
          >
            <el-option
              v-for="s in symbolOptions"
              :key="s"
              :label="s"
              :value="s"
            />
          </el-select>
          <el-button
            size="small"
            :loading="loading"
            @click="$emit('refresh')"
          >
            刷新
          </el-button>
        </div>
      </div>
    </template>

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
      <span class="source-coverage">
        {{ stats.connectedSourceCount || 0 }}/{{ stats.selectedSourceCount || selectedSources.length || sourceOptions.length }}
        源可用 · {{ formatPercent(stats.sourceCoverage ?? sourceHealth.selectedSourceCoverage) }}
      </span>
    </div>

    <div class="compare-metrics">
      <div class="metric">
        <div class="label">
          融合价
        </div>
        <div class="value">
          {{ formatCurrency(stats.fusedPrice) }}
        </div>
      </div>
      <div class="metric">
        <div class="label">
          价差
        </div>
        <div class="value">
          {{ formatDecimal(stats.spread, 4) }}
          <span v-if="hasFiniteValue(stats.spreadPercent)">({{ formatDecimal(stats.spreadPercent, 2) }}%)</span>
        </div>
      </div>
      <div class="metric">
        <div class="label">
          置信度
        </div>
        <div class="value">
          {{ formatPercent(stats.confidence) }}
        </div>
      </div>
      <div class="metric">
        <div class="label">
          时间
        </div>
        <div class="value">
          {{ displayTimestamp }}
        </div>
      </div>
    </div>

    <el-table
      :data="rows"
      size="small"
      stripe
      style="width: 100%"
    >
      <el-table-column
        prop="source"
        label="来源"
        width="120"
      >
        <template #default="{ row }">
          <span class="source-name">
            <span class="source-dot" :class="{ connected: row.connected || row.available }"></span>
            {{ row.sourceLabel || row.source }}
          </span>
        </template>
      </el-table-column>
      <el-table-column
        prop="price"
        label="价格"
        align="right"
      >
        <template #default="{ row }">
          {{ formatCurrency(row.price) }}
        </template>
      </el-table-column>
      <el-table-column
        prop="weight"
        label="权重"
        align="right"
      >
        <template #default="{ row }">
          {{ formatDecimal(row.weight, 3) }}
        </template>
      </el-table-column>
      <el-table-column
        prop="activeSymbols"
        label="连通"
        align="right"
      >
        <template #default="{ row }">
          <span v-if="row.connected || row.available" class="connectivity-cell">
            <span>{{ row.activeSymbols || 1 }} 个</span>
            <el-tag
              v-if="row.stale"
              type="warning"
              size="small"
              effect="plain"
            >
              心跳延迟
            </el-tag>
          </span>
          <el-tag
            v-else
            type="info"
            size="small"
            effect="plain"
          >
            离线
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column
        prop="diff"
        label="偏差"
        align="right"
      >
        <template #default="{ row }">
          {{ formatSignedDecimal(row.diff, 4) }}
        </template>
      </el-table-column>
      <el-table-column
        prop="diffPct"
        label="偏差%"
        align="right"
      >
        <template #default="{ row }">
          {{ formatSignedPercent(row.diffPct) }}
        </template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatPrice } from '@/utils/formatters'

defineOptions({ name: 'MarketSourceCompareCard' })

const props = defineProps({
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
      fusedPrice: 0,
      spread: 0,
      spreadPercent: 0,
      confidence: 0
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

const selectedSymbol = computed({
  get: () => props.symbol,
  set: value => emit('update:symbol', value)
})

const selectedSourceList = computed({
  get: () => props.selectedSources.length > 0 ? props.selectedSources : props.sourceOptions,
  set: value => emit('update:selectedSources', value)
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

const isSourceConnected = (source) => {
  const key = String(source || '').toLowerCase()
  const detail = props.sourceHealth?.connectivity?.[key]
  return Boolean(detail?.connected || props.sourceHealth?.connectedSources?.includes(key))
}

const toFiniteNumber = (value) => {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric : null
}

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
  border-radius: 12px;
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.06);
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
  color: #64748b;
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
  background: #cbd5e1;
  display: inline-block;
}

.source-dot.connected {
  background: #10b981;
}

.compare-metrics .metric {
  background: #f8fafc;
  border-radius: 10px;
  padding: 10px 12px;
  text-align: center;
}

.compare-metrics .label {
  font-size: 11px;
  color: #64748b;
  margin-bottom: 6px;
}

.compare-metrics .value {
  font-size: 16px;
  font-weight: 700;
  color: #0f172a;
}

.compare-metrics .metric:last-child .value {
  font-size: 13px;
  font-family: 'SF Mono', Monaco, monospace;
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
