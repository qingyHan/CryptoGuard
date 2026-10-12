<template>
  <span
    class="provenance-badge"
    :class="`is-${normalized.toLowerCase()}`"
    :title="description"
    :aria-label="`${normalized}：${description}`"
  >
    <span class="provenance-marker" aria-hidden="true">{{ marker }}</span>
    {{ normalized }}
  </span>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  value: { type: String, default: 'UNKNOWN' }
})

const normalized = computed(() => {
  const value = String(props.value || 'UNKNOWN').toUpperCase()
  return ['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN'].includes(value) ? value : 'UNKNOWN'
})

const description = computed(() => {
  if (normalized.value === 'OBSERVED') return '直接观测证据'
  if (normalized.value === 'SYNTHETIC') return '系统合成模拟数据，非真实观测'
  if (normalized.value === 'UNKNOWN') return '来源未声明或无法可靠判断'
  return '由观测数据计算或推导的证据'
})

const marker = computed(() => {
  if (normalized.value === 'OBSERVED') return '●'
  if (normalized.value === 'SYNTHETIC') return '!'
  if (normalized.value === 'UNKNOWN') return '?'
  return '◇'
})
</script>

<style scoped>
.provenance-badge {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  min-height: 20px;
  padding: 2px 7px;
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-full);
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
  font-size: 10px;
  font-weight: var(--font-weight-semibold);
  line-height: 1;
  white-space: nowrap;
}

.provenance-badge.is-observed {
  border-color: var(--color-up-border);
  background: var(--color-up-bg);
  color: var(--color-up);
}

.provenance-badge.is-derived {
  border-color: var(--color-brand-500);
  background: var(--color-bg-card);
  color: var(--color-brand-500);
}

.provenance-badge.is-synthetic {
  border-style: dashed;
  border-color: var(--color-warning);
  background: var(--color-warning-bg);
  color: var(--color-warning-hover);
}

.provenance-marker {
  font-family: var(--font-sans);
  font-size: 9px;
}
</style>
