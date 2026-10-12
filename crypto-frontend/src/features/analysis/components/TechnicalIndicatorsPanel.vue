<template>
  <el-row :gutter="16" class="indicators-grid">
    <!-- RSI -->
    <el-col :xs="24" :sm="12" :lg="6">
      <el-card shadow="hover" class="indicator-card">
        <div class="indicator-header">
          <span class="indicator-name">RSI (14)</span>
          <el-tag :type="getRSIStatus(indicators.rsi).type" size="small">
            {{ getRSIStatus(indicators.rsi).text }}
          </el-tag>
        </div>
        <div class="indicator-value">{{ formatNumber(indicators.rsi) }}</div>
        <el-progress
          aria-label="RSI 指标强度"
          :percentage="Math.min(indicators.rsi || 0, 100)"
          :stroke-width="8"
          :color="getRSIColor(indicators.rsi)"
        />
        <div class="indicator-hint">
          <span>超卖 &lt;30</span>
          <span>超买 &gt;70</span>
        </div>
      </el-card>
    </el-col>

    <!-- MACD -->
    <el-col :xs="24" :sm="12" :lg="6">
      <el-card shadow="hover" class="indicator-card">
        <div class="indicator-header">
          <span class="indicator-name">MACD</span>
          <el-tag :type="getMacdHistogram(indicators.macd) > 0 ? 'success' : 'danger'" size="small">
            {{ getMacdHistogram(indicators.macd) > 0 ? '多头' : '空头' }}
          </el-tag>
        </div>
        <div class="macd-values">
          <div class="macd-item">
            <span class="label">DIF</span>
            <span class="value">{{ formatNumber(indicators.macd?.dif) }}</span>
          </div>
          <div class="macd-item">
            <span class="label">DEA</span>
            <span class="value">{{ formatNumber(indicators.macd?.dea) }}</span>
          </div>
          <div class="macd-item">
            <span class="label">柱</span>
            <span
              class="value"
              :class="getMacdHistogram(indicators.macd) > 0 ? 'text-success' : 'text-danger'"
            >
              {{ formatNumber(getMacdHistogram(indicators.macd)) }}
            </span>
          </div>
        </div>
      </el-card>
    </el-col>

    <!-- 布林带 -->
    <el-col :xs="24" :sm="12" :lg="6">
      <el-card shadow="hover" class="indicator-card">
        <div class="indicator-header">
          <span class="indicator-name">布林带 (20)</span>
          <el-tag :type="bollingerStatus.type" size="small">{{ bollingerStatus.text }}</el-tag>
        </div>
        <div class="bollinger-values">
          <div class="bollinger-item">
            <span class="label">上轨</span>
            <span class="value">{{ formatPrice(indicators.bollinger?.upper) }}</span>
          </div>
          <div class="bollinger-item middle">
            <span class="label">中轨</span>
            <span class="value">{{ formatPrice(indicators.bollinger?.middle) }}</span>
          </div>
          <div class="bollinger-item">
            <span class="label">下轨</span>
            <span class="value">{{ formatPrice(indicators.bollinger?.lower) }}</span>
          </div>
        </div>
      </el-card>
    </el-col>

    <!-- KDJ -->
    <el-col :xs="24" :sm="12" :lg="6">
      <el-card shadow="hover" class="indicator-card">
        <div class="indicator-header">
          <span class="indicator-name">KDJ (9,3,3)</span>
          <el-tag :type="kdjStatus.type" size="small">{{ kdjStatus.text }}</el-tag>
        </div>
        <div class="kdj-values">
          <div class="kdj-item">
            <span class="label">K</span>
            <span class="value">{{ formatNumber(indicators.kdj?.k) }}</span>
          </div>
          <div class="kdj-item">
            <span class="label">D</span>
            <span class="value">{{ formatNumber(indicators.kdj?.d) }}</span>
          </div>
          <div class="kdj-item">
            <span class="label">J</span>
            <span
              class="value"
              :class="
                indicators.kdj?.j > 80
                  ? 'text-danger'
                  : indicators.kdj?.j < 20
                    ? 'text-success'
                    : ''
              "
            >
              {{ formatNumber(indicators.kdj?.j) }}
            </span>
          </div>
        </div>
      </el-card>
    </el-col>
  </el-row>
</template>

<script setup>
import { computed } from 'vue'
import { formatPrice, formatNumber } from '@/utils/formatters'

const props = defineProps({
  indicators: {
    type: Object,
    default: () => ({ rsi: 0, macd: {}, bollinger: {}, kdj: {} })
  },
  currentPrice: { type: Number, default: 0 }
})

const getRSIStatus = (rsi) => {
  if (rsi == null || !Number.isFinite(Number(rsi))) return { type: 'info', text: '暂无数据' }
  if (rsi > 70) return { type: 'danger', text: '超买' }
  if (rsi < 30) return { type: 'success', text: '超卖' }
  return { type: 'warning', text: '中性' }
}

const getRSIColor = (rsi) => {
  if (rsi == null) return 'var(--color-text-tertiary)'
  if (rsi > 70) return 'var(--color-down)'
  if (rsi < 30) return 'var(--color-up)'
  return 'var(--color-brand-500)'
}

const getMacdHistogram = (macd) => {
  if (!macd) return 0
  return macd.histogram ?? macd.macd ?? 0
}

const bollingerStatus = computed(() => {
  const bollinger = props.indicators.bollinger
  if (!bollinger || !bollinger.upper) return { type: 'info', text: '加载中' }
  const price = props.currentPrice
  if (price >= bollinger.upper) return { type: 'danger', text: '触及上轨' }
  if (price <= bollinger.lower) return { type: 'success', text: '触及下轨' }
  return { type: 'warning', text: '区间内' }
})

const kdjStatus = computed(() => {
  const kdj = props.indicators.kdj
  if (!kdj || kdj.j == null) return { type: 'info', text: '暂无数据' }
  if (kdj.j > 80) return { type: 'danger', text: '超买区' }
  if (kdj.j < 20) return { type: 'success', text: '超卖区' }
  if (kdj.k > kdj.d) return { type: 'success', text: '金叉' }
  return { type: 'danger', text: '死叉' }
})
</script>

<style scoped>
.indicators-grid {
  align-items: stretch;
  row-gap: 16px;
}
.indicators-grid > .el-col {
  display: flex;
}
.indicator-card {
  width: 100%;
  min-height: 228px;
}
.indicator-card :deep(.el-card__body) {
  overflow: visible;
}

.indicator-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.indicator-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.indicator-value {
  font-size: 32px;
  font-weight: 700;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
  margin-bottom: 12px;
}

.indicator-hint {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--color-text-tertiary);
  margin-top: 8px;
}

.macd-values,
.bollinger-values,
.kdj-values {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.macd-item,
.bollinger-item,
.kdj-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 6px 12px;
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
}

.macd-item .label,
.bollinger-item .label,
.kdj-item .label {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.macd-item .value,
.bollinger-item .value,
.kdj-item .value {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
}

.bollinger-item.middle {
  background: color-mix(in srgb, var(--color-info) 12%, var(--color-bg-card));
}

.text-success {
  color: var(--color-up);
}
.text-danger {
  color: var(--color-down);
}
</style>
