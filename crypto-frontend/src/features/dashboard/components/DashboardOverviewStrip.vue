<template>
  <el-row
    :gutter="16"
    class="top-section"
  >
    <el-col
      :xs="24"
      :lg="16"
    >
      <el-row :gutter="12">
        <el-col
          :xs="12"
          :sm="6"
        >
          <DashboardAssetMetricCard
            variant="btc"
            icon="₿"
            label="BTC"
            :price="coreData.btcPrice"
            :change="coreData.btcChange"
          />
        </el-col>
        <el-col
          :xs="12"
          :sm="6"
        >
          <DashboardAssetMetricCard
            variant="eth"
            icon="Ξ"
            label="ETH"
            :price="coreData.ethPrice"
            :change="coreData.ethChange"
          />
        </el-col>
        <el-col
          :xs="12"
          :sm="6"
        >
          <div
            class="mini-card alert-card clickable"
            @click="$emit('open-alerts')"
          >
            <div class="mini-header">
              <el-icon><BellFilled /></el-icon>
              <span>预警</span>
            </div>
            <div class="mini-price">
              {{ coreData.activeAlerts }}
            </div>
            <div class="mini-detail">
              <span class="critical">严重:{{ coreData.criticalAlerts }}</span>
              <span class="high">高:{{ coreData.highAlerts }}</span>
            </div>
          </div>
        </el-col>
        <el-col
          :xs="12"
          :sm="6"
        >
          <div class="mini-card system-card">
            <div class="mini-header">
              <el-icon><Connection /></el-icon>
              <span>状态</span>
            </div>
            <el-tag
              :type="systemStatusType"
              effect="dark"
              size="small"
            >
              {{ systemStatusText }}
            </el-tag>
            <div class="mini-services">
              <el-tooltip
                :content="'数据采集: ' + getStatusText(serviceStatus.kafka)"
                placement="top"
              >
                <span :class="'dot-' + serviceStatus.kafka" />
              </el-tooltip>
              <el-tooltip
                :content="'Flink: ' + getStatusText(serviceStatus.flink)"
                placement="top"
              >
                <span :class="'dot-' + serviceStatus.flink" />
              </el-tooltip>
              <el-tooltip
                :content="'API: ' + getStatusText(serviceStatus.api)"
                placement="top"
              >
                <span :class="'dot-' + serviceStatus.api" />
              </el-tooltip>
            </div>
            <div
              v-if="systemStatusType !== 'success'"
              class="error-info"
            >
              <template v-if="serviceStatus.kafka !== 'healthy'">
                采集异常
              </template>
              <template v-if="serviceStatus.flink !== 'healthy'">
                Flink异常
              </template>
              <template v-if="serviceStatus.api !== 'healthy'">
                API异常
              </template>
            </div>
          </div>
        </el-col>
      </el-row>
    </el-col>
    <el-col
      :xs="24"
      :lg="8"
    >
      <div class="realtime-stats">
        <div class="stats-header">
          <span class="live-dot" />
          <span>实时数据流</span>
          <span class="update-time">{{ currentDateTime }}</span>
        </div>
        <div class="stats-row">
          <div class="stat-item">
            <span class="stat-label">吞吐量</span>
            <span class="stat-value highlight">{{ formatNumber(dataFlow.throughput) }}<small>条/秒</small></span>
          </div>
          <div class="stat-item">
            <span class="stat-label">总处理</span>
            <span class="stat-value">{{ formatNumber(dataFlow.totalProcessed) }}<small>条</small></span>
          </div>
          <div class="stat-item">
            <span class="stat-label">延迟</span>
            <span
              class="stat-value"
              :class="coreData.dataLatency > 100 ? 'warning' : ''"
            >{{ coreData.dataLatency }}<small>ms</small></span>
          </div>
        </div>
      </div>
    </el-col>
  </el-row>
</template>

<script setup>
import { BellFilled, Connection } from '@element-plus/icons-vue'
import { formatInteger as formatNumber } from '@/utils/formatters'
import DashboardAssetMetricCard from './DashboardAssetMetricCard.vue'
defineEmits(['open-alerts'])

defineProps({
  coreData: { type: Object, required: true },
  dataFlow: { type: Object, required: true },
  serviceStatus: { type: Object, required: true },
  systemStatusType: { type: String, required: true },
  systemStatusText: { type: String, required: true },
  currentDateTime: { type: String, default: '' }
})

const getStatusText = (status) => {
  const texts = {
    healthy: '正常',
    warning: '警告',
    error: '异常'
  }
  return texts[status] || status
}
</script>

<style scoped lang="scss">
.top-section {
  margin-bottom: 12px;
}

.mini-card {
  padding: 16px 18px;
  border-radius: 12px;
  background: white;
  box-shadow: 0 2px 8px rgba(0,0,0,0.06);
  transition: all 0.2s;
  height: 100%;

  &:hover {
    transform: translateY(-2px);
    box-shadow: 0 4px 12px rgba(0,0,0,0.1);
  }

  &.alert-card {
    border-left: 4px solid #ff4d4f;
    cursor: pointer;
  }
  &.system-card {
    border-left: 4px solid #13c2c2;
  }
  &.clickable:hover {
    background: #fff5f5;
  }

  .mini-header {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 8px;
    font-size: 13px;
    color: #64748b;
    font-weight: 500;
  }

  .mini-price {
    font-size: 26px;
    font-weight: 700;
    color: #1e293b;
    margin-bottom: 6px;
  }

  .mini-detail {
    font-size: 11px;
    display: flex;
    gap: 8px;
    .critical { color: #ef4444; }
    .high { color: #f97316; }
  }

  .mini-services {
    display: flex;
    gap: 6px;
    margin-top: 6px;

    span {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      cursor: pointer;

      &.dot-healthy { background: #10b981; }
      &.dot-warning { background: #f59e0b; }
      &.dot-error { background: #ef4444; }
    }
  }

  .error-info {
    font-size: 10px;
    color: #ef4444;
    margin-top: 4px;
    font-weight: 500;
  }
}

.realtime-stats {
  background: linear-gradient(135deg, #1e3a5f 0%, #0f172a 100%);
  border-radius: 12px;
  padding: 14px 18px;
  color: white;
  height: 100%;

  .stats-header {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 12px;
    font-size: 13px;

    .live-dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: #10b981;
      animation: pulse 1.5s infinite;
    }

    .update-time {
      margin-left: auto;
      font-size: 11px;
      opacity: 0.7;
    }
  }

  .stats-row {
    display: flex;
    justify-content: space-between;

    .stat-item {
      text-align: center;

      .stat-label {
        display: block;
        font-size: 11px;
        opacity: 0.7;
        margin-bottom: 4px;
      }

      .stat-value {
        font-size: 20px;
        font-weight: 700;

        &.highlight { color: #60a5fa; }
        &.warning { color: #f59e0b; }

        small {
          font-size: 12px;
          opacity: 0.7;
        }
      }
    }
  }
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.4; }
}
</style>
