<template>
  <div class="link-health" :class="freshnessClass" role="status" aria-live="polite">
    <RealtimeStatusCard
      class="lh-realtime"
      :active="wsConnected"
      :connected="fallbackAvailable"
      :reconnecting="appStore.wsReconnecting"
      title=""
      variant="inline"
      compact
    />
    <span class="lh-sep" />
    <span class="lh-fresh" :title="freshnessTitle">
      <span class="lh-fresh-label">数据</span>
      <span class="lh-fresh-value">{{ freshnessText }}</span>
    </span>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useAppStore } from '@/stores'
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'

defineOptions({ name: 'LinkHealthIndicator' })

// 新鲜度阈值（毫秒）
const FRESH_MS = 5_000 // < 5s 实时
const NORMAL_MS = 30_000 // < 30s 正常；>= 滞后

const appStore = useAppStore()

// 每秒滴答的"现在"，用于实时重算 staleness（不依赖外部时钟）
const now = ref(Date.now())
let timer = null
onMounted(() => {
  timer = setInterval(() => {
    now.value = Date.now()
  }, 1000)
})
onUnmounted(() => {
  if (timer) clearInterval(timer)
})

const wsConnected = computed(() => appStore.wsConnected)
const fallbackAvailable = computed(
  () => !['offline', 'error'].includes(String(appStore.systemHealth || '').toLowerCase())
)

const lastUpdateMs = computed(() => {
  const v = appStore.lastDataUpdate
  if (!v) return null
  const t = v instanceof Date ? v.getTime() : new Date(v).getTime()
  return Number.isNaN(t) ? null : t
})

const stalenessMs = computed(() => {
  if (lastUpdateMs.value === null) return null
  return Math.max(0, now.value - lastUpdateMs.value)
})

const freshnessText = computed(() => {
  const s = stalenessMs.value
  if (s === null) return '等待数据'
  if (s < 1000) return '实时'
  if (s < 60_000) return `${Math.floor(s / 1000)}s 前`
  if (s < 3_600_000) return `${Math.floor(s / 60_000)}m 前`
  return `${Math.floor(s / 3_600_000)}h 前`
})

const freshnessClass = computed(() => {
  const s = stalenessMs.value
  if (!wsConnected.value) return fallbackAvailable.value ? 'is-fallback' : 'is-offline'
  if (s === null) return 'is-waiting'
  if (s < FRESH_MS) return 'is-fresh'
  if (s < NORMAL_MS) return 'is-normal'
  return 'is-stale'
})

const freshnessTitle = computed(() => {
  if (stalenessMs.value === null) return '尚未收到实时数据'
  return `最后一条实时数据于 ${Math.floor(stalenessMs.value / 1000)} 秒前`
})

// 暴露给测试
defineExpose({ stalenessMs, freshnessClass, freshnessText })
</script>

<style scoped lang="scss">
.link-health {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 10px;
  border-radius: var(--radius-md);
  background: var(--color-bg-elevated);
  border: 1px solid var(--color-border-base);
  font-size: var(--text-xs);
  line-height: 1;
  color: var(--color-text-secondary);
  transition:
    background-color var(--duration-fast) var(--ease-out),
    border-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.lh-realtime {
  flex: 0 0 auto;
}

:deep(.lh-realtime.realtime-status-card.inline) {
  padding: 0;
  background: transparent;
}

.lh-sep {
  width: 1px;
  height: 12px;
  background: var(--color-border-base);
}

.lh-fresh {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-variant-numeric: tabular-nums;
}

.lh-fresh-label {
  color: var(--color-text-tertiary);
}

.lh-fresh-value {
  font-weight: var(--font-weight-bold);
}

.link-health.is-fresh .lh-fresh-value {
  color: var(--color-success);
}

.link-health.is-normal .lh-fresh-value {
  color: var(--color-text-secondary);
}

.link-health.is-stale .lh-fresh-value,
.link-health.is-fallback .lh-fresh-value {
  color: var(--color-warning-text);
}

.link-health.is-stale,
.link-health.is-fallback {
  background: var(--color-warning-bg);
  border-color: color-mix(in srgb, var(--color-warning) 45%, var(--color-border-base));
}

.link-health.is-offline {
  background: var(--color-danger-bg);
  border-color: color-mix(in srgb, var(--color-danger) 45%, var(--color-border-base));
}

.link-health.is-offline .lh-fresh-value {
  color: var(--color-danger-text);
}

.link-health.is-waiting .lh-fresh-value {
  color: var(--color-text-tertiary);
}
</style>
