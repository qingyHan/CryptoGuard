<template>
  <el-card shadow="hover" class="confluence-card">
    <template #header>
      <div class="card-header">
        <div>
          <span class="card-title">多周期共振</span>
          <span class="card-subtitle">{{ data?.symbol || '-' }}</span>
        </div>
        <div class="header-tags">
          <el-tag :type="statusType" size="small">{{ statusText }}</el-tag>
          <el-tag :type="signalType" size="small">{{ data?.signal || 'HOLD' }}</el-tag>
        </div>
      </div>
    </template>

    <div class="confluence-summary">
      <div class="summary-item">
        <span class="summary-label">主导方向</span>
        <strong>{{ directionText }}</strong>
      </div>
      <div class="summary-item">
        <span class="summary-label">置信度</span>
        <el-progress
          aria-label="多周期信号置信度"
          :percentage="confidence"
          :stroke-width="8"
          :color="confidenceColor"
        />
      </div>
      <div class="summary-item">
        <span class="summary-label">覆盖</span>
        <strong>{{ data?.availableCount || 0 }}/{{ data?.expectedCount || 4 }}</strong>
      </div>
    </div>

    <div class="timeframe-grid">
      <div v-for="frame in timeframeRows" :key="frame.timeframe" class="timeframe-cell">
        <div class="timeframe-head">
          <strong>{{ frame.timeframe }}</strong>
          <el-tag :type="directionTagType(frame.direction)" size="small">
            {{ directionLabel(frame.direction) }}
          </el-tag>
        </div>
        <div class="metric-row">
          <span>RSI</span>
          <b>{{ formatMetric(frame.rsi, 2) }}</b>
        </div>
        <div class="metric-row">
          <span>MACD</span>
          <b>{{ formatMetric(frame.macd, 4) }}</b>
        </div>
        <div class="metric-row">
          <span>强度</span>
          <b>{{ formatMetric(frame.strength, 1) }}</b>
        </div>
      </div>
    </div>

    <div v-if="riskFlags.length" class="risk-row">
      <el-tag v-for="flag in riskFlags" :key="flag" size="small" type="warning">
        {{ flag }}
      </el-tag>
    </div>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  data: { type: Object, default: () => ({}) }
})

const timeframeRows = computed(() =>
  Array.isArray(props.data?.timeframes) ? props.data.timeframes : []
)
const riskFlags = computed(() => (Array.isArray(props.data?.riskFlags) ? props.data.riskFlags : []))
const confidence = computed(() => Math.max(0, Math.min(Number(props.data?.confidence || 0), 100)))

const statusText = computed(() => {
  const status = String(props.data?.status || 'NO_DATA')
  return (
    {
      STRONG_CONFLUENCE: '强共振',
      CONFLUENCE: '共振',
      DIVERGENCE: '背离',
      CONFLICT: '冲突',
      MIXED: '混合',
      INSUFFICIENT_DATA: '数据不足'
    }[status] || status
  )
})

const directionText = computed(() => directionLabel(props.data?.dominantDirection))

const statusType = computed(() => {
  const status = String(props.data?.status || '')
  if (status === 'STRONG_CONFLUENCE' || status === 'CONFLUENCE') return 'success'
  if (status === 'DIVERGENCE' || status === 'CONFLICT') return 'warning'
  return 'info'
})

const signalType = computed(() => {
  const signal = String(props.data?.signal || '')
  if (signal === 'BUY') return 'success'
  if (signal === 'SELL') return 'danger'
  return 'info'
})

const confidenceColor = computed(() => {
  if (confidence.value >= 70) return 'var(--color-success)'
  if (confidence.value >= 45) return 'var(--color-brand-500)'
  return 'var(--color-warning)'
})

const directionLabel = (direction) => {
  const value = String(direction || 'NEUTRAL')
  if (value === 'BULLISH') return '偏多'
  if (value === 'BEARISH') return '偏空'
  return '中性'
}

const directionTagType = (direction) => {
  const value = String(direction || 'NEUTRAL')
  if (value === 'BULLISH') return 'success'
  if (value === 'BEARISH') return 'danger'
  return 'info'
}

const formatMetric = (value, digits = 2) => {
  if (value === null || value === undefined || value === '') return '-'
  return Number(value).toFixed(digits)
}
</script>

<style scoped>
.confluence-card {
  border: 1px solid var(--color-border-base);
  height: auto;
  overflow: visible;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text-primary);
}

.card-subtitle {
  margin-left: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.header-tags {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.confluence-summary {
  display: grid;
  grid-template-columns: 140px minmax(180px, 1fr) 100px;
  gap: 16px;
  align-items: center;
  margin-bottom: 14px;
}

.summary-item {
  min-width: 0;
}

.summary-label {
  display: block;
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.summary-item strong {
  font-size: 18px;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
}

.timeframe-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.timeframe-cell {
  min-width: 0;
  padding: 10px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-hover);
  min-height: 118px;
}

.timeframe-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.metric-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
  line-height: 1.9;
}

.metric-row b {
  color: var(--color-text-primary);
  font-weight: 650;
  font-family: var(--font-mono);
}

.risk-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 12px;
}

@media (max-width: 1024px) {
  .confluence-summary {
    grid-template-columns: 1fr;
  }

  .timeframe-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .card-header {
    align-items: flex-start;
    flex-direction: column;
  }

  .timeframe-grid {
    grid-template-columns: 1fr;
  }
}
</style>
