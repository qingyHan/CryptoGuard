<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>预警管理</span>
        <div class="controls">
          <el-button @click="$emit('mark-all-read')" :disabled="selectedAlerts.length === 0">
            批量标记已读 ({{ selectedAlerts.length }})
          </el-button>
          <el-button
            type="danger"
            @click="$emit('batch-delete')"
            :disabled="selectedAlerts.length === 0"
          >
            <el-icon><Delete /></el-icon>
            批量删除 ({{ selectedAlerts.length }})
          </el-button>
          <el-button type="warning" plain @click="$emit('clean-expired')"> 清理过期预警 </el-button>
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
        <el-select
          v-model="queryForm.alertType"
          aria-label="预警类型"
          placeholder="全部"
          clearable
          style="width: 130px"
        >
          <el-option
            v-for="option in alertTypeOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="严重程度">
        <el-select
          v-model="queryForm.severity"
          aria-label="严重程度"
          placeholder="全部"
          clearable
          style="width: 100px"
        >
          <el-option label="严重" value="CRITICAL" />
          <el-option label="高" value="HIGH" />
          <el-option label="中" value="MEDIUM" />
          <el-option label="低" value="LOW" />
        </el-select>
      </el-form-item>

      <el-form-item label="阅读状态">
        <el-select
          v-model="queryForm.isRead"
          aria-label="阅读状态"
          placeholder="全部"
          clearable
          style="width: 100px"
        >
          <el-option label="未读" :value="false" />
          <el-option label="已读" :value="true" />
        </el-select>
      </el-form-item>

      <el-form-item label="生命周期">
        <el-select
          v-model="queryForm.lifecycleStatus"
          aria-label="生命周期"
          placeholder="全部"
          clearable
          style="width: 110px"
        >
          <el-option label="待处理" value="OPEN" />
          <el-option label="已确认" value="ACKED" />
          <el-option label="已解除" value="RESOLVED" />
        </el-select>
      </el-form-item>

      <el-form-item>
        <el-button type="primary" @click="$emit('query')">查询</el-button>
        <el-button @click="$emit('reset-query')">重置</el-button>
        <span v-if="hasPendingFilters" role="status">条件已修改，点击查询生效</span>
      </el-form-item>
    </el-form>

    <div class="active-filters" v-if="hasActiveFilters">
      <span class="filter-label">已提交筛选:</span>
      <el-tag v-if="submittedQuery.symbol" closable @close="clearFilter('symbol')">
        交易对: {{ submittedQuery.symbol }}
      </el-tag>
      <el-tag
        v-if="submittedQuery.alertType"
        closable
        @close="clearFilter('alertType')"
        type="success"
      >
        类型: {{ getAlertTypeName(submittedQuery.alertType) }}
      </el-tag>
      <el-tag
        v-if="submittedQuery.severity"
        closable
        @close="clearFilter('severity')"
        :type="getSeverityTagType(submittedQuery.severity)"
      >
        严重程度: {{ getSeverityName(submittedQuery.severity) }}
      </el-tag>
      <el-tag
        v-if="submittedQuery.isRead !== ''"
        closable
        @close="clearFilter('isRead')"
        type="info"
      >
        状态: {{ submittedQuery.isRead ? '已读' : '未读' }}
      </el-tag>
      <el-tag
        v-if="submittedQuery.lifecycleStatus"
        closable
        @close="clearFilter('lifecycleStatus')"
        type="warning"
      >
        生命周期: {{ getLifecycleName(submittedQuery.lifecycleStatus) }}
      </el-tag>
      <el-button size="small" link @click="$emit('reset-query')">清空所有筛选</el-button>
    </div>

    <LoadErrorPlaceholder
      :loading="loading"
      :error="loadError"
      :data-state="dataState"
      :empty="!loading && !loadError && alertList.length === 0"
      :empty-text="
        hasActiveFilters
          ? '当前筛选条件没有匹配的预警，可清空筛选后重试'
          : '尚未收到预警，异常规则命中后会在此展示记录'
      "
      :empty-action-text="hasActiveFilters ? '清空筛选' : '重新加载'"
      @retry="$emit('load-alerts')"
      @empty-action="hasActiveFilters ? $emit('reset-query') : $emit('load-alerts')"
    >
      <!-- 添加 aria-label 帮助屏幕阅读器识别表格用途 -->
      <el-table
        :scrollbar-tabindex="0"
        :data="alertList"
        style="width: 100%"
        :row-class-name="getRowClassName"
        aria-label="预警记录列表"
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
        <el-table-column prop="dedupCount" label="聚合" width="90" align="right">
          <template #default="{ row }">
            <el-tag v-if="(row.dedupCount || 1) > 1" type="warning" size="small">
              x{{ row.dedupCount }}
            </el-tag>
            <span v-else class="no-data">-</span>
          </template>
        </el-table-column>
        <el-table-column prop="currentPrice" label="当前价格" width="120" align="right">
          <template #default="{ row }"> ${{ formatPrice(row.currentPrice) }} </template>
        </el-table-column>
        <el-table-column prop="changePercent" label="涨跌幅" width="100" align="right">
          <template #default="{ row }">
            <span
              v-if="row.changePercent != null"
              :class="row.changePercent >= 0 ? 'price-up' : 'price-down'"
            >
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
        <!--
        操作列改造：原 6 按钮平铺 width=340 必然遮挡或挤出 fixed 列，重构为：
          • 主操作（2 个，高频）：详情 / 智能追因 —— 直接显示
          • 次级动作收进 dropdown："已读 / 协作对话 / 解除 / 删除"
        每个按钮的回调事件签名保持不变，父组件零改动。
      -->
        <el-table-column label="操作" width="220" fixed="right" align="center">
          <template #default="{ row }">
            <div class="action-buttons">
              <el-button
                type="primary"
                size="small"
                link
                @click="$emit('view-detail', row)"
                class="action-link"
              >
                详情
              </el-button>
              <el-button
                type="info"
                size="small"
                link
                @click="$emit('view-why', row)"
                class="action-link"
              >
                智能追因
              </el-button>
              <el-dropdown trigger="click" @command="handleRowCommand($event, row)">
                <el-button size="small" link class="action-link more-link">
                  更多
                  <el-icon class="el-icon--right"><ArrowDown /></el-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="mark-read" v-if="!row.isRead">
                      <el-icon><Check /></el-icon> 标为已读
                    </el-dropdown-item>
                    <el-dropdown-item command="view-chart">
                      <el-icon><TrendCharts /></el-icon> 在K线看这一刻
                    </el-dropdown-item>
                    <el-dropdown-item command="start-chat">
                      <el-icon><ChatDotRound /></el-icon> 让 Copilot 解释
                    </el-dropdown-item>
                    <el-dropdown-item command="resolve" v-if="row.lifecycleStatus !== 'RESOLVED'">
                      <el-icon><CircleCheck /></el-icon> 解除告警
                    </el-dropdown-item>
                    <el-dropdown-item command="delete" divided>
                      <el-icon class="delete-action"><Delete /></el-icon>
                      <span class="delete-action">删除</span>
                    </el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div class="alerts-pagination-row">
        <el-select
          v-model="pagination.size"
          aria-label="每页预警条数"
          class="page-size-select"
          @change="$emit('size-change', $event)"
        >
          <el-option
            v-for="size in [20, 50, 100, 200]"
            :key="size"
            :label="`${size} 条/页`"
            :value="size"
          />
        </el-select>
        <el-pagination
          v-model:current-page="pagination.page"
          v-model:page-size="pagination.size"
          :total="pagination.total"
          aria-label="预警列表分页"
          layout="total, prev, pager, next, jumper"
          @current-change="$emit('page-change', $event)"
          class="alerts-pagination"
        />
      </div>
    </LoadErrorPlaceholder>
  </el-card>
</template>

<script setup>
import {
  Delete,
  Refresh,
  ArrowDown,
  Check,
  ChatDotRound,
  CircleCheck,
  TrendCharts
} from '@element-plus/icons-vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import { alertTypeOptions, useAlertPresentation } from '@/composables/useAlertPresentation'

defineProps({
  queryForm: {
    type: Object,
    required: true
  },
  submittedQuery: {
    type: Object,
    required: true
  },
  hasPendingFilters: {
    type: Boolean,
    default: false
  },
  selectedAlerts: {
    type: Array,
    default: () => []
  },
  loading: {
    type: Boolean,
    default: false
  },
  loadError: {
    type: [String, Boolean],
    default: ''
  },
  dataState: {
    type: Object,
    default: null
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
  'clear-filter',
  'reset-query',
  'size-change',
  'page-change',
  'selection-change',
  'mark-read',
  'view-detail',
  'view-why',
  'resolve',
  'delete',
  'start-chat',
  'view-chart'
])

/**
 * Dropdown 命令分发：在 dropdown 内部按需 emit 出原事件，
 * 父组件 AlertsWorkspace 监听契约完全不变。
 */
function handleRowCommand(command, row) {
  switch (command) {
    case 'mark-read':
      emit('mark-read', row.id)
      break
    case 'start-chat':
      emit('start-chat', row)
      break
    case 'view-chart':
      emit('view-chart', row)
      break
    case 'resolve':
      emit('resolve', row.id)
      break
    case 'delete':
      emit('delete', row.id)
      break
  }
}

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
  emit('clear-filter', field)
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
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-sm);
}

.active-filters {
  margin-bottom: 20px;
  padding: 12px;
  background: color-mix(in srgb, var(--color-brand-500) 9%, var(--color-bg-card));
  border: 1px solid color-mix(in srgb, var(--color-brand-500) 25%, var(--color-border-base));
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-label {
  font-weight: 500;
  color: var(--color-brand-500);
}

.price-up {
  color: var(--color-up);
  font-weight: 500;
}

.price-down {
  color: var(--color-down);
  font-weight: 500;
}

.no-data {
  color: var(--color-text-tertiary);
  font-weight: 400;
}

:deep(.el-table .el-table__body tr.unread-row > td.el-table__cell) {
  background-color: color-mix(in srgb, var(--color-brand-500) 7%, var(--color-bg-card));
  font-weight: 500;
}

/* 操作列：2 主操作 + 更多 dropdown 三档紧凑布局 */
.action-buttons {
  display: flex;
  gap: 12px;
  justify-content: center;
  align-items: center;
  flex-wrap: nowrap;
}

.action-link.el-button {
  padding: 2px 4px;
  font-size: 13px;
}

.more-link.el-button {
  color: var(--color-text-secondary);
}

.delete-action {
  color: var(--color-danger);
}

.alerts-pagination {
  justify-content: flex-end;
}

.alerts-pagination-row {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: var(--space-2);
  margin-top: var(--space-5);
}

.page-size-select {
  width: 112px;
}
.more-link.el-button:hover {
  color: var(--color-brand-500);
}
</style>
