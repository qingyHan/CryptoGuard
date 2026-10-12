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
      <span v-if="lastUpdateText" class="banner-time">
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

const visible = computed(
  () =>
    appStore.wsReconnecting ||
    !appStore.wsConnected ||
    appStore.systemHealth === 'degraded' ||
    appStore.systemHealth === 'offline' ||
    appStore.systemHealth === 'warning' ||
    appStore.systemHealth === 'error'
)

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
  return '监测链路异常'
})

const detail = computed(() => {
  if (appStore.wsReconnecting) return '正在恢复 WebSocket 订阅，页面保留最新快照。'
  if (stateClass.value === 'offline')
    return 'API 或 WebSocket 健康状态异常，请关注关键指标刷新时间。'
  if (stateClass.value === 'fallback') return '当前使用 HTTP 轮询兜底，行情与预警仍会持续刷新。'
  if (appStore.serviceStatus.sources === 'warning')
    return '行情源已降级，请检查来源覆盖与数据质量。'
  if (appStore.serviceStatus.sources === 'error') return '行情源健康检查失败，不能确认来源可用性。'
  return '已监测服务存在异常，请检查运行总览。'
})

const chipText = computed(() => {
  if (appStore.wsReconnecting) return 'RECONNECT'
  if (stateClass.value === 'offline') return 'OFFLINE'
  if (appStore.wsConnected) return 'WS ONLINE'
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
  border-bottom: 1px solid var(--color-border-base);
  background: var(--color-warning-bg);
  color: var(--color-warning-text);
}

.global-realtime-banner.offline {
  background: var(--color-danger-bg);
  color: var(--color-danger-text);
}

.global-realtime-banner.degraded {
  background: var(--color-bg-hover);
  color: var(--color-text-secondary);
}

.global-realtime-banner.reconnecting {
  background: color-mix(in srgb, var(--color-brand-500) 12%, var(--color-bg-card));
  color: var(--color-accent-text);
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
  /* 保持提示文字与浅色警示背景的 AA 对比度，避免时间信息变成低对比度装饰文本。 */
  opacity: 1;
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
  animation: realtime-pulse var(--duration-pulse-fast) var(--ease-in-out) infinite;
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

@media (max-width: 768px) {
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
