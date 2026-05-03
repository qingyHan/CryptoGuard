<template>
  <div class="realtime-status-bar">
    <div class="status-left">
      <RealtimeStatusCard
        :active="isLive"
        :connected="wsConnected"
        :reconnecting="wsReconnecting"
        title=""
        variant="inline"
        compact
        standby-label="POLLING"
        offline-label="OFFLINE"
        reconnecting-label="RECONNECT"
      />
      <span class="update-info">
        <el-icon><Clock /></el-icon>
        最后更新: {{ lastUpdateTime }}
      </span>
      <span class="refresh-countdown">
        {{ refreshPlanLabel }}: {{ refreshCountdown }}s
      </span>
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
  wsConnected: {
    type: Boolean,
    default: false
  },
  wsReconnecting: {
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
  background: linear-gradient(135deg, #eaf3fb 0%, #d6eaff 100%);
  color: #2d3a4a;
  padding: 14px 20px;
  border-radius: 8px;
  margin-bottom: 20px;
  box-shadow: 0 2px 8px rgba(111, 168, 220, 0.1);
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
  color: #4a5568;
  display: flex;
  align-items: center;
  gap: 4px;
}

.refresh-countdown {
  color: #e67e22;
  font-weight: 500;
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

@media (max-width: 1200px) {
  .status-left {
    gap: 12px;
  }
}
</style>
