<template>
  <div
    class="realtime-status-card"
    :class="[variant, statusClass, { compact }]"
    :aria-label="ariaLabel"
  >
    <span class="realtime-dot" />
    <div class="realtime-copy">
      <div
        v-if="title"
        class="stat-label"
      >
        {{ title }}
      </div>
      <div
        class="stat-value"
        :class="{ compact }"
      >
        {{ statusLabel }}
      </div>
      <div
        v-if="metaText"
        class="stat-subtle"
      >
        {{ metaText }}
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  active: { type: Boolean, default: false },
  connected: { type: Boolean, default: false },
  reconnecting: { type: Boolean, default: false },
  title: { type: String, default: '实时链路' },
  liveLabel: { type: String, default: 'LIVE' },
  standbyLabel: { type: String, default: 'POLLING' },
  offlineLabel: { type: String, default: 'OFFLINE' },
  reconnectingLabel: { type: String, default: 'RECONNECTING' },
  liveMeta: { type: String, default: '' },
  standbyMeta: { type: String, default: '' },
  offlineMeta: { type: String, default: '' },
  reconnectingMeta: { type: String, default: '' },
  variant: {
    type: String,
    default: 'card',
    validator: value => ['card', 'inline', 'stat'].includes(value)
  },
  compact: { type: Boolean, default: false },
  showMeta: { type: Boolean, default: false }
})

const statusClass = computed(() => {
  if (props.reconnecting) return 'reconnecting'
  if (props.active) return 'live'
  if (props.connected) return 'standby'
  return 'offline'
})

const statusLabel = computed(() => {
  switch (statusClass.value) {
    case 'live':
      return props.liveLabel
    case 'standby':
      return props.standbyLabel
    case 'reconnecting':
      return props.reconnectingLabel
    default:
      return props.offlineLabel
  }
})

const metaText = computed(() => {
  if (!props.showMeta) return ''
  switch (statusClass.value) {
    case 'live':
      return props.liveMeta
    case 'standby':
      return props.standbyMeta
    case 'reconnecting':
      return props.reconnectingMeta
    default:
      return props.offlineMeta
  }
})

const ariaLabel = computed(() => `${props.title || '实时状态'}: ${statusLabel.value}`)
</script>

<style scoped>
.realtime-status-card {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  color: #1f2937;
}

.realtime-status-card.card,
.realtime-status-card.stat {
  width: 100%;
  min-height: 72px;
}

.realtime-status-card.inline {
  gap: 8px;
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.55);
}

.realtime-status-card.stat {
  justify-content: flex-start;
}

.realtime-dot {
  width: 9px;
  height: 9px;
  flex: 0 0 auto;
  border-radius: 50%;
  background: #94a3b8;
  box-shadow: 0 0 0 3px rgba(148, 163, 184, 0.16);
}

.realtime-status-card.live .realtime-dot {
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.18);
  animation: realtimePulse 1.6s ease-in-out infinite;
}

.realtime-status-card.standby .realtime-dot {
  background: #f59e0b;
  box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.18);
}

.realtime-status-card.reconnecting .realtime-dot {
  background: #3b82f6;
  box-shadow: 0 0 0 3px rgba(59, 130, 246, 0.18);
  animation: realtimePulse 1.2s ease-in-out infinite;
}

.realtime-copy {
  min-width: 0;
}

.stat-label {
  font-size: 12px;
  color: #64748b;
  line-height: 1.2;
}

.stat-value {
  margin-top: 3px;
  font-size: 18px;
  font-weight: 700;
  line-height: 1.1;
  color: #334155;
}

.stat-value.compact,
.realtime-status-card.inline .stat-value {
  margin-top: 0;
  font-size: 13px;
  letter-spacing: 0;
}

.realtime-status-card.live .stat-value {
  color: #059669;
}

.realtime-status-card.standby .stat-value {
  color: #d97706;
}

.realtime-status-card.offline .stat-value {
  color: #64748b;
}

.realtime-status-card.reconnecting .stat-value {
  color: #2563eb;
}

.stat-subtle {
  margin-top: 4px;
  font-size: 12px;
  color: #94a3b8;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

@keyframes realtimePulse {
  0%,
  100% {
    transform: scale(1);
    opacity: 1;
  }
  50% {
    transform: scale(1.22);
    opacity: 0.62;
  }
}
</style>
