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
      <span class="lh-fresh-label">行情</span>
      <span class="lh-fresh-value">{{ freshnessText }}</span>
    </span>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useAppStore, useMarketStore } from '@/stores'
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'
import { parseDateTime } from '@/utils/datetime'

defineOptions({ name: 'LinkHealthIndicator' })

// 新鲜度阈值（毫秒）
const FRESH_MS = 5_000 // < 5s 实时
const NORMAL_MS = 30_000 // < 30s 正常；>= 滞后

const appStore = useAppStore()
const marketStore = useMarketStore()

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
  () =>
    appStore.lastDataUpdate && now.value - new Date(appStore.lastDataUpdate).getTime() < NORMAL_MS
)

const sourceTimes = computed(() => {
  const quote = appStore.realtimePrices.get(marketStore.selectedSymbol)
  const sources = Object.keys(quote?.sourcePrices ?? {})
  if (!sources.length) return []
  return sources.map((source) => {
    const raw = quote.sourceEventTimes?.[source]
    return raw == null ? null : (parseDateTime(raw)?.getTime() ?? null)
  })
})

const clockSkew = computed(() => sourceTimes.value.some((time) => time > now.value + FRESH_MS))
const stalenessMs = computed(() => {
  const times = sourceTimes.value
  if (!times.length || times.some((time) => time === null || time <= 0) || clockSkew.value)
    return null
  return Math.max(0, now.value - Math.min(...times))
})

const freshnessText = computed(() => {
  if (clockSkew.value) return '时钟异常'
  const s = stalenessMs.value
  if (s === null) return '时间未知'
  if (s < 1000) return '实时'
  if (s < 60_000) return `${Math.floor(s / 1000)}s 前`
  if (s < 3_600_000) return `${Math.floor(s / 60_000)}m 前`
  return `${Math.floor(s / 3_600_000)}h 前`
})

const freshnessClass = computed(() => {
  const s = stalenessMs.value
  if (!wsConnected.value) return fallbackAvailable.value ? 'is-fallback' : 'is-offline'
  if (clockSkew.value) return 'is-stale'
  if (s === null) return 'is-waiting'
  if (s < FRESH_MS) return 'is-fresh'
  if (s < NORMAL_MS) return 'is-normal'
  return 'is-stale'
})

const freshnessTitle = computed(() => {
  const received = appStore.lastDataUpdate
    ? `${Math.max(0, Math.floor((now.value - new Date(appStore.lastDataUpdate).getTime()) / 1000))} 秒前收到`
    : '尚未收到'
  const age =
    stalenessMs.value === null
      ? clockSkew.value
        ? '来源事件时间超前，请检查时钟'
        : '来源事件时间未知'
      : `最早参与来源的事件距今 ${Math.floor(stalenessMs.value / 1000)} 秒`
  return `${marketStore.selectedSymbol}：${age}；${received}。LIVE 仅表示推送连接在线；行情年龄按本次融合参与来源中最早的事件计算，不使用融合重算或浏览器收取时间，也不证明缺席来源在线。`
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
