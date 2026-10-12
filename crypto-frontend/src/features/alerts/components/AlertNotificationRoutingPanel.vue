<template>
  <el-card
    shadow="hover"
    class="routing-card"
    :data-state="dataState.state"
    :aria-busy="dataState.state === 'loading'"
  >
    <template #header>
      <div class="routing-header">
        <div>
          <span class="routing-title">通知路由</span>
          <span class="routing-subtitle">站内通知 + 外部渠道投递记录</span>
        </div>
        <div class="header-actions">
          <el-button
            v-if="
              dataState.state !== 'permission-denied' &&
              (dataState.retryable || (summary.retryBacklog || 0) > 0)
            "
            size="small"
            type="warning"
            plain
            :disabled="dataState.state === 'loading'"
            @click="dataState.retryable ? $emit('reload') : $emit('retry')"
          >
            {{ dataState.retryable ? '重新读取' : '重试失败' }}
          </el-button>
          <el-tag :type="healthType" size="small">{{ healthText }}</el-tag>
        </div>
      </div>
    </template>

    <el-alert
      v-if="dataState.state === 'loading'"
      class="routing-load-alert"
      type="info"
      :closable="false"
      show-icon
    >
      正在读取通知路由概览…
    </el-alert>

    <el-alert
      v-if="dataState.retryable"
      class="routing-load-alert"
      type="warning"
      :closable="false"
      show-icon
    >
      {{
        dataState.state === 'degraded'
          ? '刷新失败，以下为上次成功读取的数据。'
          : '通知路由概览暂不可用。'
      }}
      点击“重新读取”仅刷新概览，不会重投通知。
    </el-alert>

    <el-alert
      v-if="dataState.state === 'permission-denied'"
      type="warning"
      :closable="false"
      show-icon
    >
      无权读取通知路由，请确认登录状态和访问权限。
    </el-alert>

    <template
      v-if="
        !['error', 'permission-denied'].includes(dataState.state) &&
        (dataState.state !== 'loading' || hasSnapshot)
      "
    >
      <div class="routing-grid">
        <div class="route-metric">
          <span>最近投递成功</span>
          <strong>{{ summary.recentDelivered || 0 }}</strong>
        </div>
        <div class="route-metric">
          <span>待读通知</span>
          <strong>{{ summary.unreadNotifications || 0 }}</strong>
        </div>
        <div class="route-metric">
          <span>失败</span>
          <strong class="danger">{{ summary.recentFailed || 0 }}</strong>
        </div>
        <div class="route-metric">
          <span>跳过</span>
          <strong>{{ summary.recentSkipped || 0 }}</strong>
        </div>
        <div class="route-metric">
          <span>重试积压</span>
          <strong class="danger">{{ summary.retryBacklog || 0 }}</strong>
        </div>
        <div class="route-metric">
          <span>等待发送</span>
          <strong>{{ summary.recentPending || 0 }}</strong>
        </div>
      </div>

      <div class="routing-body">
        <div class="subscription-block">
          <div class="block-title">订阅交易对</div>
          <div v-if="subscriptions.length" class="symbol-row">
            <el-tag v-for="symbol in subscriptions" :key="symbol" size="small">
              {{ symbol }}
            </el-tag>
          </div>
          <div v-else class="empty-line">未配置订阅</div>
        </div>

        <div class="channel-block">
          <div class="block-title">渠道状态</div>
          <div class="channel-row">
            <div v-for="channel in channels" :key="channel.channel" class="channel-item">
              <span>{{ channel.channel }}</span>
              <el-tag :type="channel.enabled ? 'success' : 'info'" size="small">
                {{ channel.status }}
              </el-tag>
            </div>
          </div>
        </div>
      </div>

      <div class="governance-row">
        <div class="governance-item">
          <span>静默时段</span>
          <el-tag :type="quietHours.active ? 'warning' : 'success'" size="small">
            {{ quietHours.active ? '生效中' : '未生效' }}
          </el-tag>
          <strong>{{ quietWindowText }}</strong>
        </div>
        <div class="governance-item">
          <span>疲劳交易对</span>
          <div v-if="fatiguedSymbols.length" class="symbol-row compact">
            <el-tag v-for="symbol in fatiguedSymbols" :key="symbol" type="warning" size="small">
              {{ symbol }}
            </el-tag>
          </div>
          <strong v-else>无</strong>
        </div>
        <div class="governance-item">
          <span>路由规则</span>
          <strong>{{ rules.length }}</strong>
          <small>{{ enabledRuleCount }} 启用</small>
        </div>
      </div>

      <el-table
        :scrollbar-tabindex="0"
        :data="deliveries"
        height="220"
        size="small"
        class="delivery-table"
      >
        <el-table-column prop="symbol" label="交易对" width="110" />
        <el-table-column prop="severity" label="等级" width="90">
          <template #default="{ row }">
            <el-tag :type="severityType(row.severity)" size="small">
              {{ row.severity || '-' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="deliveryStatus" label="送达" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row.deliveryStatus)" size="small">
              {{ statusText(row.deliveryStatus) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="channel" label="渠道" width="184" show-overflow-tooltip />
        <el-table-column prop="routingReason" label="原因" min-width="160" />
        <el-table-column prop="createdAt" label="时间" min-width="150">
          <template #default="{ row }">
            {{ formatTime(row.createdAt) }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="86">
          <template #default="{ row }">
            <el-button
              v-if="row.deliveryStatus === 'DELIVERED' && row.channel === 'IN_APP_WEBSOCKET'"
              size="small"
              link
              type="primary"
              @click="$emit('read', row.id)"
            >
              已读
            </el-button>
            <span v-else class="empty-line">-</span>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatDateTime } from '@/utils/datetime'

const props = defineProps({
  data: { type: Object, default: () => ({}) },
  dataState: { type: Object, default: () => ({ state: 'success', retryable: false }) }
})

defineEmits(['read', 'retry', 'reload'])

const hasSnapshot = computed(
  () =>
    Object.keys(props.data?.summary || {}).length > 0 ||
    ['subscriptions', 'channels', 'deliveries', 'rules'].some(
      (key) => props.data?.[key]?.length > 0
    )
)

const summary = computed(() => props.data?.summary || {})
const subscriptions = computed(() =>
  Array.isArray(props.data?.subscriptions) ? props.data.subscriptions : []
)
const channels = computed(() => (Array.isArray(props.data?.channels) ? props.data.channels : []))
const deliveries = computed(() =>
  Array.isArray(props.data?.deliveries) ? props.data.deliveries : []
)
const quietHours = computed(() => props.data?.quietHours || {})
const fatigue = computed(() => props.data?.fatigue || {})
const rules = computed(() => (Array.isArray(props.data?.rules) ? props.data.rules : []))
const fatiguedSymbols = computed(() =>
  Array.isArray(fatigue.value?.fatiguedSymbols) ? fatigue.value.fatiguedSymbols : []
)
const enabledRuleCount = computed(() => rules.value.filter((rule) => rule.enabled !== false).length)
const quietWindowText = computed(() => {
  const start = quietHours.value?.startHourUtc ?? 22
  const end = quietHours.value?.endHourUtc ?? 7
  return `${start}:00-${end}:00 UTC`
})

const healthText = computed(() => {
  if (props.dataState.state === 'permission-denied') return '无权访问'
  if (props.dataState.state === 'loading') return '读取中'
  if (props.dataState.state === 'error') return '暂不可用'
  if (props.dataState.state === 'degraded') return '历史快照'
  if ((summary.value.recentFailed || 0) > 0) return '有失败'
  if ((summary.value.recentPending || 0) > 0) return '等待发送'
  if ((summary.value.recentDelivered || 0) > 0) return '投递正常'
  return '待路由'
})

const healthType = computed(() => {
  if (props.dataState.state === 'permission-denied') return 'warning'
  if (props.dataState.state === 'error') return 'danger'
  if (props.dataState.state === 'degraded') return 'warning'
  if (props.dataState.state === 'loading') return 'info'
  if ((summary.value.recentFailed || 0) > 0) return 'danger'
  if ((summary.value.recentDelivered || 0) > 0) return 'success'
  return 'info'
})

const severityType = (severity) => {
  if (severity === 'CRITICAL') return 'danger'
  if (severity === 'HIGH') return 'warning'
  if (severity === 'MEDIUM') return 'primary'
  return 'info'
}

const statusType = (status) => {
  if (status === 'DELIVERED') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'SKIPPED') return 'info'
  if (status === 'READ') return 'primary'
  return 'info'
}

const statusText = (status) => {
  return (
    {
      DELIVERED: '已投递',
      PENDING: '等待发送',
      FAILED: '失败',
      SKIPPED: '跳过',
      READ: '已读'
    }[status] ||
    status ||
    '-'
  )
}

const formatTime = (value) =>
  formatDateTime(value, { showDate: false, showSeconds: true, fallback: '-' })
</script>

<style scoped>
.routing-card {
  border: 1px solid var(--color-border-base);
  margin-bottom: 16px;
}

.routing-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.header-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

.routing-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text-primary);
}

.routing-subtitle {
  margin-left: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.routing-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.route-metric {
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-hover);
}

.route-metric span,
.block-title {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.route-metric strong {
  display: block;
  margin-top: 4px;
  font-size: 22px;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
}

.route-metric strong.danger {
  color: var(--color-danger);
}

.routing-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(280px, 0.8fr);
  gap: 14px;
  margin-bottom: 12px;
}

.subscription-block,
.channel-block {
  min-width: 0;
  padding-top: 10px;
  border-top: 1px solid var(--color-border-light);
}

.symbol-row,
.channel-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}

.symbol-row.compact {
  margin-top: 0;
}

.governance-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}

.governance-item {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-lg);
  background: var(--color-bg-card);
}

.governance-item span {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.governance-item strong {
  font-size: 12px;
  color: var(--color-text-primary);
}

.governance-item small {
  font-size: 11px;
  color: var(--color-text-secondary);
}

.channel-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 150px;
  padding: 8px 10px;
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-lg);
  background: var(--color-bg-card);
  font-size: 12px;
  color: var(--color-text-primary);
}

.delivery-table {
  margin-top: 4px;
}

.empty-line {
  color: var(--color-text-tertiary);
  font-size: 12px;
}

@media (max-width: 1024px) {
  .routing-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .routing-body,
  .governance-row {
    grid-template-columns: 1fr 1fr;
  }
}

@media (max-width: 640px) {
  .routing-grid,
  .routing-body,
  .governance-row {
    grid-template-columns: 1fr;
  }
}
</style>
