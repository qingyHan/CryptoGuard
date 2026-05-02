<template>
  <div
    v-if="visible"
    class="global-realtime-banner"
    :class="stateClass"
    role="status"
    aria-live="polite"
  >
    <div class="banner-left">
      <span class="pulse-dot" />
      <span class="banner-title">{{ title }}</span>
      <span class="banner-meta">{{ detail }}</span>
    </div>
    <div class="banner-right">
      <span class="banner-chip">{{ chipText }}</span>
      <span
        v-if="lastUpdateText"
        class="banner-time"
      >
        {{ lastUpdateText }}
      </span>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useAppStore } from '@/stores'
import { formatMonthDayTime } from '@/utils/datetime'

defineOptions({ name: 'GlobalRealtimeBanner' })

const appStore = useAppStore()

const visible = computed(() => (
  appStore.wsReconnecting
  || !appStore.wsConnected
  || appStore.systemHealth === 'degraded'
  || appStore.systemHealth === 'offline'
  || appStore.systemHealth === 'warning'
  || appStore.systemHealth === 'error'
))

const stateClass = computed(() => {
  if (appStore.wsReconnecting) return 'reconnecting'
  if (appStore.systemHealth === 'offline' || appStore.systemHealth === 'error') return 'offline'
  if (!appStore.wsConnected) return 'fallback'
  return 'degraded'
})

const title = computed(() => {
  if (appStore.wsReconnecting) return '实时通道重连中'
  if (stateClass.value === 'offline') return '实时通道不可用'
  if (stateClass.value === 'fallback') return '实时通道已降级'
  return '实时数据延迟'
})

const detail = computed(() => {
  if (appStore.wsReconnecting) return '正在恢复 WebSocket 订阅，页面保留最新快照。'
  if (stateClass.value === 'offline') return 'API 或 WebSocket 健康状态异常，请关注关键指标刷新时间。'
  if (stateClass.value === 'fallback') return '当前使用 HTTP 轮询兜底，行情与预警仍会持续刷新。'
  return '部分服务处于延迟状态，实时体验可能低于正常水平。'
})

const chipText = computed(() => {
  if (appStore.wsConnected) return 'WS ONLINE'
  if (appStore.wsReconnecting) return 'RECONNECT'
  return 'POLLING'
})

const lastUpdateText = computed(() => {
  if (!appStore.lastDataUpdate) return ''
  return `最后更新 ${formatMonthDayTime(appStore.lastDataUpdate, { showSeconds: true })}`
})
</script>

<style scoped lang="scss">
.global-realtime-banner {
  min-height: 40px;
  padding: 0 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  border-bottom: 1px solid rgba(15, 23, 42, 0.08);
  background: #fff7ed;
  color: #7c2d12;
}

.global-realtime-banner.offline {
  background: #fef2f2;
  color: #7f1d1d;
}

.global-realtime-banner.degraded {
  background: #f8fafc;
  color: #334155;
}

.global-realtime-banner.reconnecting {
  background: #eff6ff;
  color: #1e3a8a;
}

.banner-left,
.banner-right {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.banner-title {
  font-weight: 700;
  white-space: nowrap;
}

.banner-meta {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.banner-chip {
  padding: 3px 8px;
  border: 1px solid currentColor;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0;
}

.banner-time {
  font-size: 12px;
  opacity: 0.78;
  white-space: nowrap;
}

.pulse-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: currentColor;
  box-shadow: 0 0 0 4px color-mix(in srgb, currentColor 14%, transparent);
  flex: 0 0 auto;
}

.reconnecting .pulse-dot {
  animation: realtime-pulse 1.2s ease-in-out infinite;
}

@keyframes realtime-pulse {
  0%,
  100% {
    transform: scale(0.85);
    opacity: 0.65;
  }
  50% {
    transform: scale(1.1);
    opacity: 1;
  }
}

@media (max-width: 720px) {
  .global-realtime-banner {
    align-items: flex-start;
    flex-direction: column;
    padding: 10px 16px;
  }

  .banner-left,
  .banner-right {
    width: 100%;
  }

  .banner-meta {
    white-space: normal;
  }
}
</style>
