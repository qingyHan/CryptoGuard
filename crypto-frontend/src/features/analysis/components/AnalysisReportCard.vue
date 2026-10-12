<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">{{ symbol }} 综合分析报告</span>
        <span class="update-time">更新时间: {{ formatTime(lastUpdateTime) }}</span>
      </div>
    </template>
    <el-row :gutter="16">
      <!-- 趋势方向 -->
      <el-col :xs="24" :sm="8">
        <div class="report-item">
          <div class="report-label">趋势方向</div>
          <div class="report-value" :class="trendClass">
            <el-icon v-if="trend.direction === 'UP'"><Top /></el-icon>
            <el-icon v-else-if="trend.direction === 'DOWN'"><Bottom /></el-icon>
            <el-icon v-else><Minus /></el-icon>
            {{ trendText }}
          </div>
          <div class="report-detail">
            强度: {{ trend.strength || '-' }} | 变化: {{ formatPercent(trend.priceChange) }}
          </div>
        </div>
      </el-col>
      <!-- 市场情绪 -->
      <el-col :xs="24" :sm="8">
        <div class="report-item">
          <div class="report-label">市场情绪</div>
          <div class="report-value" :class="sentimentClass">
            {{ sentimentText }}
          </div>
          <div class="report-detail">情绪指数: {{ sentiment.score ?? '-' }} / 100</div>
        </div>
      </el-col>
      <!-- 波动率 -->
      <el-col :xs="24" :sm="8">
        <div class="report-item">
          <div class="report-label">波动率</div>
          <div class="report-value">
            {{ formatVolatility(volatility.current) }}
          </div>
          <div class="report-detail">
            历史平均: {{ formatVolatility(volatility.average) }} |
            <span
              :class="volatility.current > volatility.average ? 'text-warning' : 'text-success'"
            >
              {{ volatility.current > volatility.average ? '偏高' : '正常' }}
            </span>
          </div>
        </div>
      </el-col>
    </el-row>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { Top, Bottom, Minus } from '@element-plus/icons-vue'
import { formatDateTime } from '@/utils/datetime'

const props = defineProps({
  symbol: { type: String, default: '' },
  lastUpdateTime: { type: [Date, String], default: null },
  trend: { type: Object, default: () => ({ direction: '', strength: '', priceChange: 0 }) },
  sentiment: { type: Object, default: () => ({ sentiment: '', score: 0 }) },
  volatility: { type: Object, default: () => ({ current: 0, average: 0 }) }
})

const formatTime = (date) => formatDateTime(date, { showDate: true, showSeconds: true })

const formatPercent = (val) => {
  if (val === null || val === undefined) return '-'
  return (val * 100).toFixed(2) + '%'
}

const formatVolatility = (val) => {
  if (val === null || val === undefined || val === 0) return '0.00%'
  return (Number(val) * 100).toFixed(2) + '%'
}

const trendClass = computed(() => {
  const dir = props.trend.direction
  if (dir === 'UP' || dir === '上涨') return 'text-success'
  if (dir === 'DOWN' || dir === '下跌') return 'text-danger'
  return 'text-warning'
})

const trendText = computed(() => {
  const dir = props.trend.direction
  if (dir === 'UP' || dir === '上涨') return '上涨趋势'
  if (dir === 'DOWN' || dir === '下跌') return '下跌趋势'
  if (dir === 'SIDEWAYS' || dir === '震荡') return '横盘震荡'
  return dir || '分析中...'
})

const sentimentClass = computed(() => {
  const s = props.sentiment.sentiment
  if (s === 'BULLISH' || s === '乐观' || s === '看涨') return 'text-success'
  if (s === 'BEARISH' || s === '悲观' || s === '看跌') return 'text-danger'
  return 'text-warning'
})

const sentimentText = computed(() => {
  const s = props.sentiment.sentiment
  if (s === 'BULLISH' || s === '乐观' || s === '看涨') return '看涨 ↑'
  if (s === 'BEARISH' || s === '悲观' || s === '看跌') return '看跌 ↓'
  if (s === 'NEUTRAL' || s === '中性') return '中性 →'
  return s || '分析中...'
})
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.update-time {
  font-size: 12px;
  color: var(--color-text-tertiary);
}

.report-item {
  text-align: center;
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
}

.report-label {
  font-size: 13px;
  color: var(--color-text-secondary);
  margin-bottom: 6px;
}

.report-value {
  font-size: 22px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
}

.report-detail {
  font-size: 12px;
  color: var(--color-text-tertiary);
  margin-top: 6px;
}

.text-success {
  color: var(--color-up);
}
.text-danger {
  color: var(--color-down);
}
.text-warning {
  color: var(--color-warning);
}
</style>
