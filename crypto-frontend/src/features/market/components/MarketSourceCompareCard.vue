<template>
  <el-card class="compare-card">
    <template #header>
      <div class="card-header">
        <div class="header-left">
          <span class="title">多源价格对比</span>
          <el-tag
            size="small"
            type="info"
          >
            Fused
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

    <div class="compare-metrics">
      <div class="metric">
        <div class="label">
          融合价
        </div>
        <div class="value">
          $ {{ formatPrice(stats.fusedPrice) }}
        </div>
      </div>
      <div class="metric">
        <div class="label">
          价差
        </div>
        <div class="value">
          {{ Number(stats.spread || 0).toFixed(4) }}
          ({{ Number(stats.spreadPercent || 0).toFixed(2) }}%)
        </div>
      </div>
      <div class="metric">
        <div class="label">
          置信度
        </div>
        <div class="value">
          {{ (Number(stats.confidence || 0) * 100).toFixed(1) }}%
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
      />
      <el-table-column
        prop="price"
        label="价格"
        align="right"
      >
        <template #default="{ row }">
          $ {{ formatPrice(row.price) }}
        </template>
      </el-table-column>
      <el-table-column
        prop="weight"
        label="权重"
        align="right"
      >
        <template #default="{ row }">
          {{ Number(row.weight || 0).toFixed(3) }}
        </template>
      </el-table-column>
      <el-table-column
        prop="diff"
        label="偏差"
        align="right"
      >
        <template #default="{ row }">
          {{ row.diff >= 0 ? '+' : '' }}{{ Number(row.diff || 0).toFixed(4) }}
        </template>
      </el-table-column>
      <el-table-column
        prop="diffPct"
        label="偏差%"
        align="right"
      >
        <template #default="{ row }">
          {{ row.diffPct >= 0 ? '+' : '' }}{{ Number(row.diffPct || 0).toFixed(2) }}%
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
  }
})

const emit = defineEmits(['update:symbol', 'refresh'])

const selectedSymbol = computed({
  get: () => props.symbol,
  set: value => emit('update:symbol', value)
})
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
