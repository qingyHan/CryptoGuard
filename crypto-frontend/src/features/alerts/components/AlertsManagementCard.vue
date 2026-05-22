<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>预警管理</span>
        <div class="controls">
          <el-button @click="$emit('mark-all-read')" :disabled="selectedAlerts.length === 0">
            批量标记已读 ({{ selectedAlerts.length }})
          </el-button>
          <el-button type="danger" @click="$emit('batch-delete')" :disabled="selectedAlerts.length === 0">
            <el-icon><Delete /></el-icon>
            批量删除 ({{ selectedAlerts.length }})
          </el-button>
          <el-button type="warning" plain @click="$emit('clean-expired')">
            清理过期预警
          </el-button>
          <el-button type="primary" @click="$emit('load-alerts')" :loading="loading">
            <el-icon><Refresh /></el-icon>
            刷新
          </el-button>
        </div>
      </div>
    </template>

    <el-form :inline="true" :model="queryForm" class="filter-form">
      <el-form-item label="交易对">
        <SymbolSelector v-model="queryForm.symbol" width="130px" clearable placeholder="全部" />
      </el-form-item>

      <el-form-item label="预警类型">
        <el-select v-model="queryForm.alertType" placeholder="全部" clearable style="width: 130px">
          <el-option label="价格暴涨" value="PRICE_SPIKE" />
          <el-option label="价格暴跌" value="PRICE_DROP" />
          <el-option label="交易量异常" value="VOLUME_ANOMALY" />
          <el-option label="巨鲸交易" value="WHALE_TRADE" />
          <el-option label="价差套利" value="ARBITRAGE_OPPORTUNITY" />
        </el-select>
      </el-form-item>

      <el-form-item label="严重程度">
        <el-select v-model="queryForm.severity" placeholder="全部" clearable style="width: 100px">
          <el-option label="严重" value="CRITICAL" />
          <el-option label="高" value="HIGH" />
          <el-option label="中" value="MEDIUM" />
          <el-option label="低" value="LOW" />
        </el-select>
      </el-form-item>

      <el-form-item label="阅读状态">
        <el-select v-model="queryForm.isRead" placeholder="全部" clearable style="width: 100px">
          <el-option label="未读" :value="false" />
          <el-option label="已读" :value="true" />
        </el-select>
      </el-form-item>

      <el-form-item label="生命周期">
        <el-select v-model="queryForm.lifecycleStatus" placeholder="全部" clearable style="width: 110px">
          <el-option label="待处理" value="OPEN" />
          <el-option label="已确认" value="ACKED" />
          <el-option label="已解除" value="RESOLVED" />
        </el-select>
      </el-form-item>

      <el-form-item>
        <el-button type="primary" @click="$emit('query')">查询</el-button>
        <el-button @click="$emit('reset-query')">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="active-filters" v-if="hasActiveFilters">
      <span class="filter-label">当前筛选:</span>
      <el-tag
        v-if="queryForm.symbol"
        closable
        @close="clearFilter('symbol')"
      >
        交易对: {{ queryForm.symbol }}
      </el-tag>
      <el-tag
        v-if="queryForm.alertType"
        closable
        @close="clearFilter('alertType')"
        type="success"
      >
        类型: {{ getAlertTypeName(queryForm.alertType) }}
      </el-tag>
      <el-tag
        v-if="queryForm.severity"
        closable
        @close="clearFilter('severity')"
        :type="getSeverityTagType(queryForm.severity)"
      >
        严重程度: {{ getSeverityName(queryForm.severity) }}
      </el-tag>
      <el-tag
        v-if="queryForm.isRead !== ''"
        closable
        @close="clearFilter('isRead')"
        type="info"
      >
        状态: {{ queryForm.isRead ? '已读' : '未读' }}
      </el-tag>
      <el-tag
        v-if="queryForm.lifecycleStatus"
        closable
        @close="clearFilter('lifecycleStatus')"
        type="warning"
      >
        生命周期: {{ getLifecycleName(queryForm.lifecycleStatus) }}
      </el-tag>
      <el-button size="small" type="text" @click="$emit('reset-query')">清空所有筛选</el-button>
    </div>

    <!-- [L-W3] 添加 aria-label 帮助屏幕阅读器识别表格用途 -->
    <el-table
      :data="alertList"
      stripe
      style="width: 100%"
      v-loading="loading"
      :row-class-name="getRowClassName"
      aria-label="预警记录列表"
      role="table"
      @selection-change="$emit('selection-change', $event)"
    >
      <el-table-column type="selection" width="55" />
      <el-table-column prop="symbol" label="交易对" width="120">
        <template #default="{ row }">
          <el-tag>{{ row.symbol }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="alertType" label="预警类型" width="140">
        <template #default="{ row }">
          <el-tag :type="getAlertTypeTag(row.alertType)" size="small">
            {{ getAlertTypeName(row.alertType) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="message" label="预警信息" show-overflow-tooltip />
      <el-table-column prop="severity" label="严重程度" width="100">
        <template #default="{ row }">
          <el-tag :type="getSeverityType(row.severity)" effect="dark">
            {{ getSeverityName(row.severity) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="lifecycleStatus" label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="getLifecycleTag(row.lifecycleStatus)" size="small">
            {{ getLifecycleName(row.lifecycleStatus || 'OPEN') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="dedupCount" label="聚合" width="90">
        <template #default="{ row }">
          <el-tag v-if="(row.dedupCount || 1) > 1" type="warning" size="small">
            x{{ row.dedupCount }}
          </el-tag>
          <span v-else class="no-data">-</span>
        </template>
      </el-table-column>
      <el-table-column prop="currentPrice" label="当前价格" width="120">
        <template #default="{ row }">
          ${{ formatPrice(row.currentPrice) }}
        </template>
      </el-table-column>
      <el-table-column prop="changePercent" label="涨跌幅" width="100">
        <template #default="{ row }">
          <span v-if="row.changePercent != null" :class="row.changePercent >= 0 ? 'price-up' : 'price-down'">
            {{ row.changePercent >= 0 ? '+' : '' }}{{ row.changePercent }}%
          </span>
          <span v-else class="no-data">-</span>
        </template>
      </el-table-column>
      <el-table-column prop="triggerTime" label="触发时间" width="180">
        <template #default="{ row }">
          {{ formatTime(row.triggerTime) }}
        </template>
      </el-table-column>
      <el-table-column label="操作" width="340" fixed="right">
        <template #default="{ row }">
          <div class="action-buttons">
            <el-button v-if="!row.isRead" type="success" size="small" @click="$emit('mark-read', row.id)" class="action-btn read-btn">
              已读
            </el-button>
            <el-button type="primary" size="small" @click="$emit('view-detail', row)" class="action-btn detail-btn">
              详情
            </el-button>
            <el-button type="info" size="small" @click="$emit('view-why', row)" class="action-btn why-btn">
              智能追因
            </el-button>
            <el-button type="primary" size="small" @click="$emit('start-chat', row)" class="action-btn chat-btn">
              💬 协作对话
            </el-button>
            <el-button
              v-if="row.lifecycleStatus !== 'RESOLVED'"
              type="warning"
              size="small"
              @click="$emit('resolve', row.id)"
              class="action-btn resolve-btn"
            >
              解除
            </el-button>
            <el-button type="danger" size="small" @click="$emit('delete', row.id)" class="action-btn delete-btn">
              删除
            </el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-model:current-page="pagination.page"
      v-model:page-size="pagination.size"
      :page-sizes="[20, 50, 100, 200]"
      :total="pagination.total"
      layout="total, sizes, prev, pager, next, jumper"
      @size-change="$emit('size-change', $event)"
      @current-change="$emit('page-change', $event)"
      style="margin-top: 20px; justify-content: flex-end"
    />
  </el-card>
</template>

<script setup>
import { Delete, Refresh } from '@element-plus/icons-vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import { useAlertPresentation } from '@/composables/useAlertPresentation'

const props = defineProps({
  queryForm: {
    type: Object,
    required: true
  },
  selectedAlerts: {
    type: Array,
    default: () => []
  },
  loading: {
    type: Boolean,
    default: false
  },
  alertList: {
    type: Array,
    default: () => []
  },
  pagination: {
    type: Object,
    required: true
  },
  hasActiveFilters: {
    type: Boolean,
    default: false
  }
})

const emit = defineEmits([
  'mark-all-read',
  'batch-delete',
  'clean-expired',
  'load-alerts',
  'query',
  'reset-query',
  'size-change',
  'page-change',
  'selection-change',
  'mark-read',
  'view-detail',
  'view-why',
  'resolve',
  'delete',
  'start-chat'
])

const {
  getAlertTypeName,
  getAlertTypeTag,
  getSeverityName,
  getSeverityType,
  getSeverityTagType,
  getLifecycleName,
  getLifecycleTag,
  formatPrice,
  formatTime
} = useAlertPresentation()

const clearFilter = (field) => {
  props.queryForm[field] = ''
  emit('query')
}

const getRowClassName = ({ row }) => {
  return !row.isRead ? 'unread-row' : ''
}
</script>

<style scoped lang="scss">
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.controls {
  display: flex;
  gap: 10px;
}

.filter-form {
  margin-bottom: 20px;
  padding: 15px;
  background: #fafafa;
  border-radius: 4px;
}

.active-filters {
  margin-bottom: 20px;
  padding: 12px;
  background: #e6f7ff;
  border-radius: 4px;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-label {
  font-weight: 500;
  color: #1890ff;
}

.price-up {
  color: #52c41a;
  font-weight: 500;
}

.price-down {
  color: #f5222d;
  font-weight: 500;
}

.no-data {
  color: #999;
  font-weight: 400;
}

:deep(.unread-row) {
  background-color: #e6f7ff !important;
  font-weight: 500;
}

.action-buttons {
  display: flex;
  gap: 4px;
  justify-content: center;
  flex-wrap: nowrap;
}

.action-btn {
  padding: 4px 8px !important;
  border-radius: 4px !important;
  font-size: 12px !important;
  display: inline-flex !important;
  align-items: center !important;
  min-width: auto;
  justify-content: center;
}

.read-btn {
  background: linear-gradient(135deg, #b8eac7 0%, #7ed6a2 100%) !important;
  border: none !important;
  color: #2d4a3a !important;
}

.read-btn:hover {
  background: linear-gradient(135deg, #a5e0b5 0%, #6bc88e 100%) !important;
}

.detail-btn {
  background: linear-gradient(135deg, #d6eaff 0%, #a3bffa 100%) !important;
  border: none !important;
  color: #2d3a4a !important;
}

.detail-btn:hover {
  background: linear-gradient(135deg, #c5deff 0%, #8ab0f5 100%) !important;
}

.resolve-btn {
  background: linear-gradient(135deg, #ffe7b8 0%, #f7c56b 100%) !important;
  border: none !important;
  color: #7a4f01 !important;
}

.resolve-btn:hover {
  background: linear-gradient(135deg, #ffd991 0%, #efb144 100%) !important;
}

.delete-btn {
  background: linear-gradient(135deg, #ffb3b3 0%, #ffd6d6 100%) !important;
  border: none !important;
  color: #d46a6a !important;
}

.delete-btn:hover {
  background: linear-gradient(135deg, #ff9999 0%, #ffbfbf 100%) !important;
}

.why-btn {
  background: linear-gradient(135deg, #e8ccff 0%, #c084fc 100%) !important;
  border: none !important;
  color: #581c87 !important;
  font-weight: 600 !important;
}

.why-btn:hover {
  background: linear-gradient(135deg, #d8b4fe 0%, #a855f7 100%) !important;
  color: #4c1d95 !important;
}
</style>
