<template>
  <div class="alert-stats-bar">
    <RealtimeStatusCard
      class="stat-item"
      :active="wsConnected"
      :connected="fallbackAvailable"
      :reconnecting="wsReconnecting"
      title="预警监控"
      variant="stat"
      compact
    />
    <!-- 总数来自分页接口，其余统计仅覆盖当前页，不冒充全库统计。 -->
    <div class="stats-right">
      <div class="metrics-grid">
        <div class="metric-item">
          <span class="stat-label">筛选总数</span>
          <span class="stat-value">{{ pagination.total }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">本页</span>
          <span class="stat-value muted">{{ pageCount }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">本页未读</span>
          <span class="stat-value warning">{{ unreadCount }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">本页今日</span>
          <span class="stat-value highlight">{{ todayAlerts }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">本页待处理</span>
          <span class="stat-value warning">{{ lifecycleCounts.OPEN }}</span>
        </div>
        <div class="metric-item">
          <span class="stat-label">本页降噪</span>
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
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'

defineProps({
  pageCount: { type: Number, default: 0 },
  wsConnected: {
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
  flex: 0 0 180px;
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
  grid-template-columns: repeat(6, 92px);
}

.metric-item {
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: flex-start;
  gap: var(--space-2);
  padding: var(--space-5) var(--space-1) var(--space-5) var(--space-3);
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
  gap: var(--space-1);
  padding: 0 var(--space-2);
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

@media (max-width: 1024px) {
  .alert-stats-bar {
    min-height: 88px;
  }

  .stat-item {
    flex-basis: 180px;
  }

  .metrics-grid {
    grid-template-columns: repeat(6, 92px);
  }

  .severity-stat {
    padding-right: var(--space-4);
  }
}
</style>
