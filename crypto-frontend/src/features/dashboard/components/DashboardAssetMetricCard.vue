<template>
  <div
    class="mini-card"
    :class="`${variant}-card`"
  >
    <div class="mini-header">
      <span class="crypto-icon">{{ icon }}</span>
      <span>{{ label }}</span>
    </div>
    <div class="mini-price">
      <span class="currency">$</span>{{ formatPrice(price) }}
    </div>
    <div
      class="mini-change"
      :class="change >= 0 ? 'up' : 'down'"
    >
      {{ change >= 0 ? '+' : '' }}{{ (change || 0).toFixed(2) }}%
    </div>
  </div>
</template>

<script setup>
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
  border-radius: 12px;
  background: white;
  box-shadow: 0 2px 8px rgba(0,0,0,0.06);
  transition: all 0.2s;
  height: 100%;

  &:hover {
    transform: translateY(-2px);
    box-shadow: 0 4px 12px rgba(0,0,0,0.1);
  }

  &.btc-card {
    border-left: 4px solid #f7931a;
    .crypto-icon { color: #f7931a; }
  }

  &.eth-card {
    border-left: 4px solid #627eea;
    .crypto-icon { color: #627eea; }
  }
}

.mini-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
  font-size: 13px;
  color: #64748b;
  font-weight: 500;

  .crypto-icon {
    font-size: 18px;
    font-weight: bold;
  }
}

.mini-price {
  font-size: 26px;
  font-weight: 700;
  color: #1e293b;
  margin-bottom: 6px;

  .currency {
    font-size: 16px;
    font-weight: 500;
    color: #64748b;
    margin-right: 2px;
  }
}

.mini-change {
  font-size: 14px;
  font-weight: 600;

  &.up { color: #10b981; }
  &.down { color: #ef4444; }
}
</style>
