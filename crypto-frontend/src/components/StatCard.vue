<template>
  <div class="stat-card" :class="[`variant-${variant}`, { clickable }]" @click="clickable && $emit('click')">
    <!-- 图标区 -->
    <div v-if="icon || $slots.icon" class="stat-icon">
      <slot name="icon">
        <span>{{ icon }}</span>
      </slot>
    </div>

    <!-- 内容区 -->
    <div class="stat-body">
      <div class="stat-label">{{ label }}</div>

      <div class="stat-value-row">
        <span class="stat-value" :class="valueClass">
          {{ formattedValue }}
        </span>
        <span v-if="unit" class="stat-unit">{{ unit }}</span>
        <span
          v-if="trend !== null"
          class="stat-trend"
          :class="trendClass"
        >
          {{ trendLabel }}
        </span>
      </div>

      <div v-if="subtitle" class="stat-subtitle">{{ subtitle }}</div>
    </div>

    <!-- 加载骨架 -->
    <div v-if="loading" class="stat-skeleton" />
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  /** 指标标签 */
  label: { type: String, required: true },
  /** 指标值；null 时显示 -- */
  value: { type: [Number, String], default: null },
  /** 单位（显示在值后） */
  unit: { type: String, default: '' },
  /** 格式化函数，优先使用 */
  formatter: { type: Function, default: null },
  /** 小数位数 */
  decimals: { type: Number, default: 2 },
  /** 涨跌幅（+/- %, null 表示不显示） */
  trend: { type: Number, default: null },
  /** 副标题 */
  subtitle: { type: String, default: '' },
  /** 图标 emoji 或文字 */
  icon: { type: String, default: '' },
  /** 卡片风格 default | success | warning | danger | info */
  variant: { type: String, default: 'default' },
  /** 是否加载中（显示骨架屏） */
  loading: { type: Boolean, default: false },
  /** 是否可点击 */
  clickable: { type: Boolean, default: false },
  /** 是否以颜色表示值正负 */
  colorize: { type: Boolean, default: false },
})

defineEmits(['click'])

const formattedValue = computed(() => {
  if (props.value === null || props.value === undefined) return '--'
  if (props.formatter) return props.formatter(props.value)
  if (typeof props.value === 'number') {
    return props.value.toLocaleString('zh-CN', {
      minimumFractionDigits: props.decimals,
      maximumFractionDigits: props.decimals,
    })
  }
  return String(props.value)
})

const valueClass = computed(() => {
  if (!props.colorize || props.value === null) return ''
  const num = Number(props.value)
  if (isNaN(num)) return ''
  return num > 0 ? 'positive' : num < 0 ? 'negative' : ''
})

const trendClass = computed(() => {
  if (props.trend === null) return ''
  return props.trend >= 0 ? 'trend-up' : 'trend-down'
})

const trendLabel = computed(() => {
  if (props.trend === null) return ''
  const sign = props.trend >= 0 ? '▲' : '▼'
  return `${sign} ${Math.abs(props.trend).toFixed(2)}%`
})
</script>

<style scoped>
.stat-card {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 12px;
  background: var(--bg-card, #1e2635);
  border: 1px solid var(--border-card, #2a3450);
  border-radius: 8px;
  padding: 16px;
  overflow: hidden;
  transition: border-color 0.2s, transform 0.1s;
}

.stat-card.clickable { cursor: pointer; }
.stat-card.clickable:hover { border-color: #4299e1; transform: translateY(-1px); }

/* Variants */
.variant-success { border-left: 3px solid #48bb78; }
.variant-warning { border-left: 3px solid #f6ad55; }
.variant-danger  { border-left: 3px solid #fc8181; }
.variant-info    { border-left: 3px solid #63b3ed; }

.stat-icon {
  font-size: 24px;
  opacity: 0.8;
  flex-shrink: 0;
  margin-top: 2px;
}

.stat-body { flex: 1; min-width: 0; }

.stat-label {
  font-size: 11px;
  color: var(--text-muted, #718096);
  text-transform: uppercase;
  letter-spacing: 0.5px;
  margin-bottom: 4px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stat-value-row {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
}

.stat-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--text-primary, #e2e8f0);
  line-height: 1.2;
}

.stat-value.positive { color: #48bb78; }
.stat-value.negative { color: #fc8181; }

.stat-unit {
  font-size: 12px;
  color: var(--text-muted, #718096);
}

.stat-trend {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 5px;
  border-radius: 3px;
}

.trend-up   { color: #48bb78; background: rgba(72, 187, 120, 0.12); }
.trend-down { color: #fc8181; background: rgba(252, 129, 129, 0.12); }

.stat-subtitle {
  margin-top: 4px;
  font-size: 11px;
  color: var(--text-muted, #718096);
}

/* Skeleton overlay */
.stat-skeleton {
  position: absolute;
  inset: 0;
  background: linear-gradient(
    90deg,
    rgba(30, 38, 53, 0) 0%,
    rgba(99, 179, 237, 0.08) 50%,
    rgba(30, 38, 53, 0) 100%
  );
  background-size: 200% 100%;
  animation: shimmer 1.4s infinite;
  border-radius: 8px;
}

@keyframes shimmer {
  0%   { background-position: 200% center; }
  100% { background-position: -200% center; }
}
</style>
