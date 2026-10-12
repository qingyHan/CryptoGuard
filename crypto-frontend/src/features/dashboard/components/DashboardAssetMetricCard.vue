<template>
  <div class="mini-card" :class="`${variant}-card`">
    <div class="mini-header">
      <span class="crypto-icon">{{ icon }}</span>
      <span>{{ label }}</span>
    </div>
    <div class="mini-price">
      <template v-if="hasPrice"
        ><span class="currency">$</span><AnimatedNumber :value="price" :formatter="formatPrice"
      /></template>
      <span v-else aria-label="价格未知">—</span>
    </div>
    <div class="mini-change" :class="hasChange ? (change >= 0 ? 'up' : 'down') : ''">
      <template v-if="hasChange">{{ change >= 0 ? '+' : '' }}{{ change.toFixed(2) }}%</template>
      <span v-else>涨跌幅未知</span>
    </div>
    <div v-if="statusText" class="mini-status" role="status">{{ statusText }}</div>
  </div>
</template>

<script setup>
import AnimatedNumber from '@/features/dashboard/components/AnimatedNumber.vue'
import { computed } from 'vue'
import { formatPrice } from '@/utils/formatters'

const props = defineProps({
  state: { type: String, default: 'success' },
  observedAt: { type: Number, default: null },
  variant: {
    type: String,
    required: true
  },
  icon: {
    type: String,
    required: true
  },
  label: {
    type: String,
    required: true
  },
  price: {
    type: Number,
    default: null
  },
  change: {
    type: Number,
    default: null
  }
})
const hasPrice = computed(() => Number.isFinite(props.price) && props.price > 0)
const hasChange = computed(() => hasPrice.value && Number.isFinite(props.change))
const statusText = computed(
  () =>
    ({
      loading: '加载中',
      empty: '暂无数据',
      error: '数据不可用',
      stale: '报价未更新 · 上次数据',
      'permission-denied': '无权查看'
    })[props.state] ??
    (Number.isFinite(props.observedAt) && props.observedAt > 0 ? '' : '行情时间未知')
)
</script>

<style scoped lang="scss">
.mini-card {
  padding: 16px 18px;
  border-radius: var(--radius-xl);
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  box-shadow: var(--shadow-xs);
  transition: box-shadow var(--duration-base) var(--ease-out);
  height: 100%;

  &:hover {
    box-shadow: var(--shadow-sm);
  }

  &.btc-card {
    border-left: 4px solid var(--color-asset-btc);
    .crypto-icon {
      color: var(--color-asset-btc);
    }
  }

  &.eth-card {
    border-left: 4px solid var(--color-asset-eth);
    .crypto-icon {
      color: var(--color-asset-eth);
    }
  }
}

.mini-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-size: 13px;
  color: var(--color-text-secondary);
  font-weight: 500;

  .crypto-icon {
    font-size: 18px;
    font-weight: bold;
  }
}

.mini-price {
  font-size: 26px;
  font-weight: 700;
  color: var(--color-text-primary);
  font-variant-numeric: tabular-nums;
  margin-bottom: 6px;

  .currency {
    font-size: 16px;
    font-weight: 500;
    color: var(--color-text-secondary);
    margin-right: 2px;
  }
}

.mini-change {
  font-size: 14px;
  font-weight: 600;

  &.up {
    color: var(--color-up-text);
  }
  &.down {
    color: var(--color-down-text);
  }
}

.mini-status {
  margin-top: var(--space-1);
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
}
</style>
