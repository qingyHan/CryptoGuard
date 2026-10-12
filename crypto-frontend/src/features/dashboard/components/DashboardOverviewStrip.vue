<template>
  <el-row :gutter="16" class="top-section">
    <el-col :xs="24" :lg="16">
      <el-row :gutter="16">
        <el-col :xs="12" :sm="6">
          <DashboardAssetMetricCard
            variant="btc"
            icon="₿"
            label="BTC"
            :price="coreData.btcPrice"
            :change="coreData.btcChange"
            :state="coreData.btcState"
            :observed-at="coreData.btcObservedAt"
          />
        </el-col>
        <el-col :xs="12" :sm="6">
          <DashboardAssetMetricCard
            variant="eth"
            icon="Ξ"
            label="ETH"
            :price="coreData.ethPrice"
            :change="coreData.ethChange"
            :state="coreData.ethState"
            :observed-at="coreData.ethObservedAt"
          />
        </el-col>
        <el-col :xs="12" :sm="6">
          <button
            type="button"
            class="mini-card alert-card clickable"
            aria-label="打开预警管理"
            @click="$emit('open-alerts')"
          >
            <div class="mini-header">
              <el-icon><BellFilled /></el-icon>
              <span>预警</span>
            </div>
            <div class="mini-price">
              <AnimatedNumber :value="coreData.activeAlerts" :formatter="formatNumber" />
            </div>
            <div class="mini-detail">
              <span class="critical">严重:{{ coreData.criticalAlerts }}</span>
              <span class="high">高:{{ coreData.highAlerts }}</span>
            </div>
          </button>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="mini-card system-card">
            <div class="mini-header">
              <el-icon><Connection /></el-icon>
              <span>状态</span>
            </div>
            <el-tag :type="systemStatusType" effect="dark" size="small">
              {{ systemStatusText }}
            </el-tag>
            <div class="mini-services">
              <el-tooltip
                v-for="(label, key) in serviceLabels"
                :key="key"
                :content="label + ': ' + getStatusText(serviceStatus[key])"
                placement="top"
              >
                <span
                  :class="'dot-' + (serviceStatus[key] || 'unknown')"
                  role="img"
                  :aria-label="label + ': ' + getStatusText(serviceStatus[key])"
                />
              </el-tooltip>
            </div>
            <div v-if="systemStatusType !== 'success'" class="error-info">
              <template v-for="(label, key) in serviceLabels" :key="key">
                <span v-if="serviceStatus[key] !== 'healthy'">
                  {{ label }}：{{ getStatusText(serviceStatus[key]) }}
                </span>
              </template>
            </div>
          </div>
        </el-col>
      </el-row>
    </el-col>
    <el-col :xs="24" :lg="8">
      <div class="realtime-stats">
        <div class="stats-header">
          <span>数据流统计</span>
          <span class="update-time" title="本机时钟，不代表数据更新时间">{{
            currentDateTime
          }}</span>
        </div>
        <div class="stats-row">
          <div class="stat-item">
            <span class="stat-label">吞吐量</span>
            <span class="stat-value highlight">
              <AnimatedNumber :value="dataFlow.throughput" :formatter="formatNumber" />
              <small>条/秒</small>
            </span>
          </div>
          <div class="stat-item">
            <span class="stat-label">总处理</span>
            <span class="stat-value">
              <AnimatedNumber :value="dataFlow.totalProcessed" :formatter="formatNumber" />
              <small>条</small>
            </span>
          </div>
          <div class="stat-item">
            <span class="stat-label">行情请求耗时</span>
            <span class="stat-value data-latency">
              <template v-if="Number.isFinite(coreData.marketRequestDurationMs)">
                <AnimatedNumber
                  :value="coreData.marketRequestDurationMs"
                  :formatter="formatNumber"
                />
                <small>ms</small>
              </template>
              <span v-else>—</span>
            </span>
          </div>
        </div>
      </div>
    </el-col>
  </el-row>
</template>

<script setup>
import { BellFilled, Connection } from '@element-plus/icons-vue'
import AnimatedNumber from '@/features/dashboard/components/AnimatedNumber.vue'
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

const serviceLabels = {
  kafka: 'Kafka',
  flink: 'Flink',
  api: 'API',
  clickhouse: 'ClickHouse',
  sources: '行情源'
}

const getStatusText = (status) => {
  const texts = {
    healthy: '正常',
    warning: '警告',
    error: '异常',
    degraded: '降级',
    offline: '离线'
  }
  return texts[status] || '待确认'
}
</script>

<style scoped lang="scss">
.top-section {
  margin-bottom: 12px;
}

.mini-card {
  width: 100%;
  padding: 16px 18px;
  border-radius: var(--radius-xl);
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  box-shadow: var(--shadow-xs);
  transition: box-shadow var(--duration-base) var(--ease-out);
  height: 100%;
  color: inherit;
  font: inherit;
  text-align: left;

  &:hover {
    box-shadow: var(--shadow-sm);
  }

  &.alert-card {
    border-left: 4px solid var(--color-danger);
    cursor: pointer;
  }
  &.system-card {
    border-left: 4px solid var(--color-info);
  }
  &.clickable:hover {
    background: var(--color-danger-bg);
  }

  .mini-header {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 8px;
    font-size: 13px;
    color: var(--color-text-secondary);
    font-weight: 500;
  }

  .mini-price {
    font-size: 26px;
    font-weight: 700;
    color: var(--color-text-primary);
    font-variant-numeric: tabular-nums;
    margin-bottom: 6px;
  }

  .mini-detail {
    font-size: 11px;
    display: flex;
    gap: 8px;
    .critical {
      color: var(--color-severity-critical);
    }
    .high {
      color: var(--color-severity-high-text);
    }
  }

  .mini-services {
    display: flex;
    gap: 6px;
    margin-top: 6px;

    span {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: var(--color-text-secondary);
      cursor: pointer;

      &.dot-healthy {
        background: var(--color-success);
      }
      &.dot-warning,
      &.dot-degraded {
        background: var(--color-warning);
      }
      &.dot-error,
      &.dot-offline {
        background: var(--color-danger);
      }
    }
  }

  .error-info {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 8px;
    font-size: 10px;
    color: var(--color-text-secondary);
    margin-top: 4px;
    font-weight: 500;
  }
}

.realtime-stats {
  background: var(--color-nav-surface);
  border: 1px solid var(--color-nav-border);
  border-radius: var(--radius-xl);
  padding: 14px 18px;
  color: var(--color-nav-text-strong);
  height: 100%;

  .stats-header {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 12px;
    font-size: 13px;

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

        &.highlight {
          color: var(--color-brand-300);
        }
        &.warning {
          color: var(--color-warning);
        }

        small {
          font-size: 12px;
          color: inherit;
        }
      }
    }
  }
}
</style>
