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
    <!--
      [UI 一致性修复]
      原"总预警 = pagination.total" 是"当前筛选 + 分页结果的总数"，
      会出现 总预警=0 但 未读=29 / 严重=1 的语义矛盾（筛选清空 list 时）。
      改用 severityCounts 四档累加，保证与 未读 / 待处理 / 严重高中低 同口径。
    -->
    <div class="stats-right">
      <div class="metrics-grid">
        <div class="metric-item">
          <span class="stat-label">总预警</span>
          <span class="stat-value">{{ totalAlertsCount }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">本页</span>
          <span class="stat-value muted">{{ pagination.total }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">未读</span>
          <span class="stat-value warning">{{ unreadCount }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">今日新增</span>
          <span class="stat-value highlight">{{ todayAlerts }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">待处理</span>
          <span class="stat-value warning">{{ lifecycleCounts.OPEN }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">已降噪</span>
          <span class="stat-value muted">{{ suppressedCount }}</span>
        </div>
      </div>

      <div class="severity-stat">
        <span class="severity-tag critical">严重 {{ severityCounts.CRITICAL }}</span>
        <span class="severity-tag high">高 {{ severityCounts.HIGH }}</span>
        <span class="severity-tag medium">中 {{ severityCounts.MEDIUM }}</span>
        <span class="severity-tag low">低 {{ severityCounts.LOW }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'

const props = defineProps({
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

// 总预警：取 severity 四档累加，避免与分页 total 语义混淆
const totalAlertsCount = computed(() => {
  const s = props.severityCounts || {}
  return (s.CRITICAL || 0) + (s.HIGH || 0) + (s.MEDIUM || 0) + (s.LOW || 0)
})
</script>

<style scoped lang="scss">
/* 顶部统计条：克制配色（白底 + 细边），紧凑高密度 */
.alert-stats-bar {
  display: flex;
  align-items: stretch;
  gap: 0;
  padding: 0;
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  margin-bottom: var(--space-5);
  color: var(--color-text-primary);
  box-shadow: var(--shadow-xs);
  min-height: 96px;
  overflow: hidden;
}

.stat-item {
  flex: 0 0 240px;
  display: grid;
  grid-template-columns: auto 1fr;
  align-items: center;
  gap: var(--space-3);
  padding: 0 var(--space-5);
  border-right: 1px solid var(--color-border-light);
}

.stats-right {
  margin-left: auto;
  display: flex;
  align-items: stretch;
  justify-content: flex-end;
  min-width: 0;
}

.metrics-grid {
  display: grid;
  grid-template-columns: repeat(6, 118px);
}

.metric-item {
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: flex-start;
  gap: var(--space-2);
  padding: var(--space-5) var(--space-2) var(--space-5) var(--space-4);
  border-right: 1px solid var(--color-border-light);
}

.metric-item:first-child {
  border-left: 1px solid var(--color-border-light);
}

.stat-label {
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
  font-weight: var(--font-weight-semibold);
  line-height: var(--leading-tight);
  white-space: nowrap;
}

.stat-value {
  font-size: var(--text-lg);
  font-weight: var(--font-weight-bold);
  color: var(--color-text-primary);
  font-variant-numeric: tabular-nums;
  line-height: var(--leading-tight);
}

.stat-value.warning {
  color: var(--color-warning);
}

.stat-value.highlight {
  color: var(--color-brand-600);
}

.stat-value.muted {
  color: var(--color-text-tertiary);
}

.severity-stat {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-2);
  padding: 0 var(--space-4);
  min-width: max-content;
}

.severity-tag {
  padding: var(--space-1) var(--space-2);
  border-radius: var(--radius-full);
  font-size: var(--text-xs);
  font-weight: var(--font-weight-semibold);
  letter-spacing: 0.02em;
  font-variant-numeric: tabular-nums;
}

.severity-tag.critical {
  background: var(--color-severity-critical-bg);
  color: var(--color-severity-critical);
}

.severity-tag.high {
  background: var(--color-severity-high-bg);
  color: var(--color-severity-high);
}

.severity-tag.medium {
  background: var(--color-severity-medium-bg);
  color: var(--color-severity-medium);
}

.severity-tag.low {
  background: var(--color-severity-low-bg);
  color: var(--color-severity-low);
}

@media (max-width: 900px) {
  .alert-stats-bar {
    min-height: 88px;
  }

  .stat-item {
    flex-basis: 200px;
  }

  .metrics-grid {
    grid-template-columns: repeat(6, 104px);
  }

  .severity-stat {
    padding-right: var(--space-4);
  }
}
</style>
