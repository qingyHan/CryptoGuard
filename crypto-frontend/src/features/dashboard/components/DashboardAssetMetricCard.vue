<template>
  <div class="mini-card" :class="`${variant}-card`">
    <div class="mini-header">
      <span class="crypto-icon">{{ icon }}</span>
      <span>{{ label }}</span>
    </div>
    <div class="mini-price">
      <span class="currency">$</span><AnimatedNumber :value="price" :formatter="formatPrice" />
    </div>
    <div class="mini-change" :class="change >= 0 ? 'up' : 'down'">
      {{ change >= 0 ? '+' : '' }}{{ (change || 0).toFixed(2) }}%
    </div>
  </div>
</template>

<script setup>
import AnimatedNumber from '@/features/dashboard/components/AnimatedNumber.vue'
import { formatPrice } from '@/utils/formatters'

defineProps({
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
    default: 0
  },
  change: {
    type: Number,
    default: 0
  }
})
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
</style>
