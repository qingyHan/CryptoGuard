<template>
  <div class="link-health" :class="freshnessClass" role="status" aria-live="polite">
    <span
      class="lh-ws"
      :class="{ live: wsConnected }"
      :title="wsConnected ? '实时通道在线' : '实时通道离线'"
    >
      <span class="lh-dot" />
      <span class="lh-ws-text">{{ wsConnected ? 'LIVE' : 'OFFLINE' }}</span>
    </span>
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
  if (!wsConnected.value) return 'is-offline'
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
  border-radius: 6px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  font-size: 12px;
  line-height: 1;
  color: #475569;
}

.lh-ws {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 700;
  color: #94a3b8;
}

.lh-ws.live {
  color: #16a34a;
}

.lh-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: currentColor;
}

.lh-ws.live .lh-dot {
  box-shadow: 0 0 0 3px color-mix(in srgb, currentColor 18%, transparent);
}

.lh-sep {
  width: 1px;
  height: 12px;
  background: #e2e8f0;
}

.lh-fresh {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-variant-numeric: tabular-nums;
}

.lh-fresh-label {
  color: #94a3b8;
}

.lh-fresh-value {
  font-weight: 700;
}

.link-health.is-fresh .lh-fresh-value {
  color: #16a34a;
}

.link-health.is-normal .lh-fresh-value {
  color: #475569;
}

.link-health.is-stale .lh-fresh-value,
.link-health.is-offline .lh-fresh-value {
  color: #b45309;
}

.link-health.is-stale,
.link-health.is-offline {
  background: #fffbeb;
  border-color: #fcd34d;
}

.link-health.is-waiting .lh-fresh-value {
  color: #94a3b8;
}
</style>
