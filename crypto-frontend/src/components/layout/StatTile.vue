<template>
  <!--
    StatTile —— 统一的统计指标卡（替代各页面五花八门的 stat-bar）
    ================================
    顶栏统计条都由若干 StatTile 横向排列组成，保持节奏一致。
    设计：
      • Label 小型大写英文/中文（弱视觉），灰
      • Value 衬线数字大字号（视觉锚点）
      • Delta 颜色编码涨跌
      • 可选 trailing-icon 槽（status dot / 趋势箭头）
  -->
  <div
    class="stat-tile"
    :class="[`stat-tile--${variant}`, { 'is-loading': loading, 'is-emphasis': emphasis }]"
  >
    <div class="stat-tile__head">
      <span class="stat-tile__label">{{ label }}</span>
      <span v-if="$slots.suffix" class="stat-tile__suffix">
        <slot name="suffix" />
      </span>
    </div>
    <div class="stat-tile__value tabular">
      <slot>{{ formattedValue }}</slot>
      <span v-if="unit" class="stat-tile__unit">{{ unit }}</span>
    </div>
    <div v-if="delta !== null && delta !== undefined" class="stat-tile__delta" :class="deltaClass">
      <span class="stat-tile__delta-arrow">{{ delta > 0 ? '↑' : delta < 0 ? '↓' : '—' }}</span>
      <span class="tabular">{{ Math.abs(delta).toFixed(2) }}%</span>
    </div>
    <div v-else-if="hint || $slots.hint" class="stat-tile__hint">
      <slot name="hint">{{ hint }}</slot>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  /** 顶部小标签（如 "总预警" / "TOTAL VOLUME 24H"） */
  label: { type: String, required: true },
  /** 主指标数字 / 文本，可被默认 slot 覆盖 */
  value: { type: [String, Number, null], default: null },
  /** 紧跟数字的小单位（如 USDT / ms / %） */
  unit: { type: String, default: '' },
  /** 涨跌百分比；正负决定颜色 */
  delta: { type: Number, default: null },
  /** 灰色辅助说明 */
  hint: { type: String, default: '' },
  /** 视觉级别 default / muted / warning / danger / cognition */
  variant: { type: String, default: 'default' },
  /** 加载占位（骨架闪烁） */
  loading: { type: Boolean, default: false },
  /** 重点强调（更大字号） */
  emphasis: { type: Boolean, default: false }
})

const formattedValue = computed(() => {
  if (props.value === null || props.value === undefined) return '—'
  if (typeof props.value === 'number') {
    return props.value.toLocaleString('en-US', { maximumFractionDigits: 2 })
  }
  return props.value
})

const deltaClass = computed(() => {
  if (props.delta > 0) return 'is-up'
  if (props.delta < 0) return 'is-down'
  return 'is-flat'
})
</script>

<style scoped lang="scss">
.stat-tile {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: var(--space-3) 0;
  min-width: 0;

  &.is-emphasis .stat-tile__value {
    font-size: var(--text-3xl);
  }
}

.stat-tile__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.stat-tile__label {
  font-size: 11px;
  font-weight: var(--font-weight-semibold);
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--color-text-tertiary);
  white-space: nowrap;
}

.stat-tile__suffix {
  display: inline-flex;
  align-items: center;
}

.stat-tile__value {
  font-family: var(--font-display);
  font-size: var(--text-xl);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-primary);
  letter-spacing: -0.01em;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
}

.stat-tile__unit {
  margin-left: 4px;
  font-family: var(--font-sans);
  font-size: var(--text-sm);
  font-weight: var(--font-weight-medium);
  color: var(--color-text-tertiary);
}

.stat-tile__delta,
.stat-tile__hint {
  font-size: var(--text-xs);
  color: var(--color-text-tertiary);
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.stat-tile__delta.is-up {
  color: var(--color-up);
}
.stat-tile__delta.is-down {
  color: var(--color-down);
}
.stat-tile__delta.is-flat {
  color: var(--color-text-tertiary);
}

.stat-tile--muted .stat-tile__value {
  color: var(--color-text-tertiary);
}
.stat-tile--warning .stat-tile__value {
  color: var(--color-warning);
}
.stat-tile--danger .stat-tile__value {
  color: var(--color-danger);
}
.stat-tile--cognition .stat-tile__value {
  color: var(--color-cognition);
}

.is-loading .stat-tile__value::after {
  content: '';
  display: inline-block;
  width: 60%;
  height: 18px;
  background: linear-gradient(
    90deg,
    var(--color-slate-100),
    var(--color-slate-200),
    var(--color-slate-100)
  );
  background-size: 200% 100%;
  border-radius: var(--radius-sm);
  animation: shimmer 1.4s ease-in-out infinite;
}

@keyframes shimmer {
  0%,
  100% {
    background-position: 0% 0;
  }
  50% {
    background-position: 100% 0;
  }
}
</style>
