<template>
  <el-row :gutter="20">
    <el-col :span="24">
      <el-card>
        <template #header>
          <div class="card-header">
            <span>
              <span
                v-if="alerts.length > 0"
                class="live-indicator"
              />
              最新预警
              <el-badge
                v-if="unreadCount > 0"
                :value="unreadCount"
              />
            </span>
            <el-button
              type="primary"
              size="small"
              @click="$emit('open-alerts')"
            >
              查看全部预警
            </el-button>
          </div>
        </template>
        <!-- [L-W3] aria-label 帮助屏幕阅读器识别表格用途 -->
        <el-table
          :data="alerts"
          stripe
          :row-class-name="getAlertRowClass"
          aria-label="最新预警列表"
          role="table"
        >
          <el-table-column
            prop="symbol"
            label="交易对"
            width="120"
          >
            <template #default="{ row }">
              <el-tag>{{ row.symbol }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="alertType"
            label="类型"
            width="140"
          >
            <template #default="{ row }">
              <el-tag
                :type="getAlertTypeTag(row.alertType)"
                size="small"
              >
                {{ getAlertTypeName(row.alertType) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="message"
            label="预警信息"
            show-overflow-tooltip
          />
          <el-table-column
            prop="severity"
            label="严重程度"
            width="100"
          >
            <template #default="{ row }">
              <el-tag
                :type="getSeverityType(row.severity)"
                effect="dark"
              >
                {{ getSeverityName(row.severity) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="currentPrice"
            label="当前价格"
            width="120"
          >
            <template #default="{ row }">
              ${{ formatPrice(row.currentPrice) }}
            </template>
          </el-table-column>
          <el-table-column
            prop="triggerTime"
            label="触发时间"
            width="180"
          >
            <template #default="{ row }">
              {{ formatTimeAgo(row.triggerTime) }}
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </el-col>
  </el-row>
</template>

<script setup>
import { parseDateTime } from '@/utils/datetime'
import { formatPrice } from '@/utils/formatters'

defineEmits(['open-alerts'])

defineProps({
  alerts: {
    type: Array,
    default: () => []
  },
  unreadCount: {
    type: Number,
    default: 0
  }
})

const formatTimeAgo = (time) => {
  if (!time) return '-'
  const parsed = parseDateTime(time)
  if (!parsed) return '-'
  const now = new Date()
  const diff = now - parsed
  if (diff < 0) return '刚刚'
  const minutes = Math.floor(diff / 60000)
  if (minutes < 1) return '刚刚'
  if (minutes < 60) return `${minutes}分钟前`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours}小时前`
  const days = Math.floor(hours / 24)
  return `${days}天前`
}

const getAlertRowClass = ({ row }) => {
  return !row.isRead ? 'unread-row' : ''
}

const getAlertTypeName = (type) => {
  const types = {
    PRICE_SPIKE: '价格暴涨',
    PRICE_DROP: '价格暴跌',
    VOLUME_ANOMALY: '交易量异常',
    WHALE_TRADE: '巨鲸交易'
  }
  return types[type] || type
}

const getAlertTypeTag = (type) => {
  const tags = {
    PRICE_SPIKE: 'danger',
    PRICE_DROP: 'warning',
    VOLUME_ANOMALY: 'success',
    WHALE_TRADE: 'info'
  }
  return tags[type] || 'info'
}

const getSeverityName = (severity) => {
  const names = {
    CRITICAL: '严重',
    HIGH: '高',
    MEDIUM: '中',
    LOW: '低'
  }
  return names[severity] || severity
}

const getSeverityType = (severity) => {
  const types = {
    CRITICAL: 'danger',
    HIGH: 'warning',
    MEDIUM: 'info',
    LOW: 'success'
  }
  return types[severity] || 'info'
}
</script>

<style scoped lang="scss">
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;

  .live-indicator {
    display: inline-block;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: #52c41a;
    margin-right: 8px;
    animation: blink 2s infinite;
  }
}

@keyframes blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.5; }
}

:deep(.unread-row) {
  background-color: #e6f7ff !important;
  font-weight: 500;
}
</style>
