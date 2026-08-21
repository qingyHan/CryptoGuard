<template>
  <div class="market-summary">
    <div class="summary-item">
      <span class="summary-label">监控币种</span>
      <span class="summary-value">{{ marketCount }}</span>
    </div>
    <div class="summary-item up">
      <span class="summary-label">上涨</span>
      <span class="summary-value">{{ upCount }}</span>
    </div>
    <div class="summary-item down">
      <span class="summary-label">下跌</span>
      <span class="summary-value">{{ downCount }}</span>
    </div>
    <div class="summary-item">
      <span class="summary-label">24H总成交量</span>
      <span class="summary-value">{{ formatVolume(totalVolume) }}</span>
    </div>
  </div>
</template>

<script setup>
import { formatVolume } from '@/utils/formatters'

defineOptions({ name: 'MarketSummaryStrip' })

defineProps({
  marketCount: {
    type: Number,
    default: 0
  },
  upCount: {
    type: Number,
    default: 0
  },
  downCount: {
    type: Number,
    default: 0
  },
  totalVolume: {
    type: Number,
    default: 0
  }
})
</script>

<style scoped>
.market-summary {
  display: flex;
  gap: 20px;
  margin-bottom: 20px;
}

.summary-item {
  flex: 1;
  background: var(--color-bg-card);
  padding: 15px 20px;
  border-radius: var(--radius-lg);
  text-align: center;
  box-shadow: var(--shadow-xs);
  border: 1px solid var(--color-border-light);
  border-left: 3px solid var(--color-brand-500);
}

.summary-item.up {
  border-left-color: var(--color-up);
}

.summary-item.down {
  border-left-color: var(--color-down);
}

.summary-label {
  display: block;
  font-size: 12px;
  color: var(--color-text-secondary);
  margin-bottom: 5px;
}

.summary-value {
  font-size: 20px;
  font-weight: bold;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

.summary-item.up .summary-value {
  color: var(--color-up);
}

.summary-item.down .summary-value {
  color: var(--color-down);
}

@media (max-width: 768px) {
  .market-summary {
    flex-wrap: wrap;
    gap: 12px;
  }

  .summary-item {
    flex: 1 1 45%;
    min-width: 120px;
    padding: 12px 16px;
  }

  .summary-value {
    font-size: 18px;
  }
}
</style>
