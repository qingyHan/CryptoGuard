<template>
  <div class="alert-stats-bar">
    <RealtimeStatusCard
      class="stat-item"
      :active="wsConnected"
      :connected="wsConnected"
      :reconnecting="wsReconnecting"
      title="预警监控"
      variant="stat"
      compact
      standby-label="POLLING"
      offline-label="OFFLINE"
      reconnecting-label="RECONNECT"
    />
    <div class="stat-item">
      <span class="stat-label">总预警</span>
      <span class="stat-value">{{ pagination.total }}</span>
    </div>
    <div class="stat-item">
      <span class="stat-label">未读</span>
      <span class="stat-value warning">{{ unreadCount }}</span>
    </div>
    <div class="stat-item">
      <span class="stat-label">今日新增</span>
      <span class="stat-value highlight">{{ todayAlerts }}</span>
    </div>
    <div class="stat-item">
      <span class="stat-label">待处理</span>
      <span class="stat-value warning">{{ lifecycleCounts.OPEN }}</span>
    </div>
    <div class="stat-item">
      <span class="stat-label">已降噪</span>
      <span class="stat-value muted">{{ suppressedCount }}</span>
    </div>
    <el-button
      type="primary"
      size="default"
      class="chat-trigger-btn"
      @click="$emit('open-chat')"
    >
      💬 智能协同大脑
    </el-button>

    <div class="stat-item severity-stat">
      <span class="severity-tag critical">严重 {{ severityCounts.CRITICAL }}</span>
      <span class="severity-tag high">高 {{ severityCounts.HIGH }}</span>
      <span class="severity-tag medium">中 {{ severityCounts.MEDIUM }}</span>
      <span class="severity-tag low">低 {{ severityCounts.LOW }}</span>
    </div>
  </div>
</template>

<script setup>
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'

defineProps({
  wsConnected: {
    type: Boolean,
    default: false
  },
  wsReconnecting: {
    type: Boolean,
    default: false
  },
  pagination: {
    type: Object,
    required: true
  },
  unreadCount: {
    type: Number,
    default: 0
  },
  todayAlerts: {
    type: Number,
    default: 0
  },
  lifecycleCounts: {
    type: Object,
    required: true
  },
  suppressedCount: {
    type: Number,
    default: 0
  },
  severityCounts: {
    type: Object,
    required: true
  }
})
</script>

<style scoped lang="scss">
.alert-stats-bar {
  display: flex;
  align-items: center;
  gap: 24px;
  padding: 14px 20px;
  background: linear-gradient(135deg, #eaf3fb 0%, #d6eaff 100%);
  border-radius: 8px;
  margin-bottom: 20px;
  color: #2d3a4a;
  box-shadow: 0 2px 8px rgba(111, 168, 220, 0.1);
}

.stat-item {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stat-label {
  opacity: 0.8;
  font-size: 14px;
  color: #4a5568;
}

.stat-value {
  font-size: 18px;
  font-weight: bold;
  color: #2d3a4a;
}

.stat-value.warning {
  color: #e67e22;
}

.stat-value.highlight {
  color: #3182ce;
}

.stat-value.muted {
  color: #64748b;
}

.chat-trigger-btn {
  margin-left: auto;
  background: linear-gradient(135deg, #8b5cf6, #c084fc);
  border: none;
  font-weight: 700;
  box-shadow: 0 2px 8px rgba(139, 92, 246, 0.35);
  transition: all 0.3s ease;

  &:hover {
    background: linear-gradient(135deg, #7c3aed, #a78bfa);
    box-shadow: 0 4px 12px rgba(139, 92, 246, 0.5);
    transform: translateY(-1px);
  }
}

.severity-stat {
  margin-left: 0;
  gap: 12px;
}

.severity-tag {
  padding: 4px 12px;
  border-radius: 12px;
  font-size: 12px;
  font-weight: 500;
}

.severity-tag.critical {
  background: rgba(220, 53, 69, 0.15);
  color: #dc3545;
}

.severity-tag.high {
  background: rgba(230, 126, 34, 0.15);
  color: #e67e22;
}

.severity-tag.medium {
  background: rgba(52, 152, 219, 0.15);
  color: #3498db;
}

.severity-tag.low {
  background: rgba(39, 174, 96, 0.15);
  color: #27ae60;
}

@media (max-width: 900px) {
  .alert-stats-bar {
    flex-wrap: wrap;
  }

  .severity-stat {
    margin-left: 0;
  }
}
</style>
