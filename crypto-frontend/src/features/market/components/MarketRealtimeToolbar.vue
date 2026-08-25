<template>
  <div class="realtime-status-bar">
    <div class="status-left">
      <RealtimeStatusCard
        :active="isLive"
        :connected="fallbackAvailable"
        :reconnecting="wsReconnecting"
        title=""
        live-label="实时推送"
        standby-label="定时刷新"
        offline-label="链路离线"
        reconnecting-label="正在重连"
        variant="inline"
        compact
      />
      <span class="update-info">
        <el-icon><Clock /></el-icon>
        最后更新: {{ lastUpdateTime }}
      </span>
      <span class="refresh-countdown"> {{ refreshPlanLabel }}: {{ refreshCountdown }}s </span>
    </div>
    <div class="status-right">
      <el-button-group size="small">
        <el-button
          :type="autoRefresh ? 'primary' : 'default'"
          @click="$emit('toggle-auto-refresh')"
        >
          <el-icon><VideoPlay v-if="!autoRefresh" /><VideoPause v-else /></el-icon>
          {{ autoRefresh ? '暂停' : '自动' }}
        </el-button>
        <el-button
          type="success"
          :loading="loading"
          aria-label="立即刷新行情"
          @click="$emit('refresh')"
        >
          <el-icon><Refresh /></el-icon>
        </el-button>
      </el-button-group>
    </div>
  </div>
</template>

<script setup>
import { Clock, Refresh, VideoPlay, VideoPause } from '@element-plus/icons-vue'
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'

defineOptions({ name: 'MarketRealtimeToolbar' })

defineProps({
  isLive: {
    type: Boolean,
    default: false
  },
  wsReconnecting: {
    type: Boolean,
    default: false
  },
  fallbackAvailable: {
    type: Boolean,
    default: false
  },
  lastUpdateTime: {
    type: String,
    default: ''
  },
  refreshPlanLabel: {
    type: String,
    default: '刷新'
  },
  refreshCountdown: {
    type: Number,
    default: 0
  },
  autoRefresh: {
    type: Boolean,
    default: true
  },
  loading: {
    type: Boolean,
    default: false
  }
})

defineEmits(['toggle-auto-refresh', 'refresh'])
</script>

<style scoped>
.realtime-status-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  background: color-mix(in srgb, var(--color-brand-500) 8%, var(--color-bg-card));
  color: var(--color-text-primary);
  padding: 14px 20px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  margin-bottom: 20px;
  box-shadow: var(--shadow-xs);
}

.status-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 24px;
  min-width: 0;
}

.status-right {
  margin-left: auto;
}

.update-info,
.refresh-countdown {
  font-size: 14px;
  color: var(--color-text-secondary);
  display: flex;
  align-items: center;
  gap: 4px;
}

.refresh-countdown {
  color: var(--color-warning);
  font-weight: 500;
}

@media (max-width: 1280px) {
  .status-left {
    gap: 12px;
  }
}

@media (max-width: 768px) {
  .realtime-status-bar {
    flex-direction: column;
    gap: 10px;
  }

  .status-left {
    flex-wrap: wrap;
    justify-content: center;
  }
}
</style>
