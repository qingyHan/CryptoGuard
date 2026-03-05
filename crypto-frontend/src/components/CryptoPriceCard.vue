<template>
  <div class="crypto-price-card" :class="[`${theme}-card`, { clickable }]" @click="handleClick">
    <div class="card-header">
      <span class="crypto-icon">{{ icon }}</span>
      <span class="crypto-label">{{ label }}</span>
      <el-tag v-if="tag" :type="tagType" size="small" class="card-tag">{{ tag }}</el-tag>
    </div>
    <div class="card-value">
      <span v-if="prefix" class="prefix">{{ prefix }}</span>
      <span class="main-value">{{ formattedValue }}</span>
      <span v-if="suffix" class="suffix">{{ suffix }}</span>
    </div>
    <div v-if="change !== null && change !== undefined" class="card-change" :class="change >= 0 ? 'up' : 'down'">
      {{ change >= 0 ? '+' : '' }}{{ changeDisplay }}
    </div>
    <div v-if="$slots.footer" class="card-footer">
      <slot name="footer" />
    </div>
  </div>
</template>

<script setup>
import { computed, defineProps, defineEmits } from 'vue'

const props = defineProps({
  icon: { type: String, default: '📊' },
  label: { type: String, required: true },
  value: { type: [Number, String], default: 0 },
  prefix: { type: String, default: '' },
  suffix: { type: String, default: '' },
  change: { type: Number, default: null },
  changeFormat: { type: String, default: 'percent' }, // 'percent' | 'value'
  decimals: { type: Number, default: 2 },
  theme: { type: String, default: 'default' }, // 'btc' | 'eth' | 'alert' | 'default'
  tag: { type: String, default: '' },
  tagType: { type: String, default: 'info' },
  clickable: { type: Boolean, default: false }
})

const emit = defineEmits(['click'])

const formattedValue = computed(() => {
  if (typeof props.value === 'string') return props.value
  if (props.value == null || isNaN(props.value)) return '--'
  return Number(props.value).toLocaleString(undefined, {
    minimumFractionDigits: props.decimals,
    maximumFractionDigits: props.decimals
  })
})

const changeDisplay = computed(() => {
  if (props.change == null) return ''
  if (props.changeFormat === 'percent') {
    return (props.change || 0).toFixed(2) + '%'
  }
  return Number(props.change).toLocaleString(undefined, { maximumFractionDigits: props.decimals })
})

const handleClick = () => {
  if (props.clickable) emit('click')
}
</script>

<style scoped>
.crypto-price-card {
  padding: 16px;
  border-radius: 12px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  transition: all 0.3s;
}
.crypto-price-card:hover {
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.08);
}
.crypto-price-card.clickable {
  cursor: pointer;
}
.card-header {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
  font-size: 14px;
  color: var(--el-text-color-secondary);
}
.crypto-icon {
  font-size: 18px;
}
.card-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--el-text-color-primary);
  line-height: 1.2;
}
.prefix, .suffix {
  font-size: 14px;
  color: var(--el-text-color-secondary);
  font-weight: 400;
}
.card-change {
  margin-top: 4px;
  font-size: 13px;
  font-weight: 600;
}
.card-change.up { color: #67c23a; }
.card-change.down { color: #f56c6c; }
.card-footer {
  margin-top: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.btc-card { border-left: 3px solid #f7931a; }
.eth-card { border-left: 3px solid #627eea; }
.alert-card { border-left: 3px solid #e6a23c; }
</style>
