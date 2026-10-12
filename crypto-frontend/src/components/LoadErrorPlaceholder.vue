<template>
  <div class="load-error-placeholder">
    <!-- Skeleton loading state -->
    <div
      v-if="isLoading"
      class="skeleton-wrapper"
      :class="`is-${skeletonVariant}`"
      role="status"
      aria-label="正在加载数据"
    >
      <el-skeleton v-if="skeletonVariant === 'chart'" animated>
        <template #template>
          <div class="chart-skeleton">
            <div class="chart-skeleton__header">
              <el-skeleton-item variant="h3" class="chart-skeleton__title" />
              <el-skeleton-item variant="button" class="chart-skeleton__control" />
            </div>
            <div class="chart-skeleton__plot" aria-hidden="true">
              <span v-for="index in 7" :key="index" :style="{ height: `${30 + index * 6}%` }" />
            </div>
            <div class="chart-skeleton__footer">
              <el-skeleton-item v-for="index in 3" :key="index" variant="text" />
            </div>
          </div>
        </template>
      </el-skeleton>
      <el-skeleton v-else :rows="rows" animated />
    </div>

    <!-- Error state with retry -->
    <div v-else-if="hasError" class="error-wrapper">
      <el-result
        icon="warning"
        :title="title || (permissionDenied ? '无权访问此数据' : '数据加载失败')"
        :sub-title="errorMessage"
      >
        <template #extra>
          <el-button v-if="canRetry" type="primary" @click="$emit('retry')"> 重新加载 </el-button>
        </template>
      </el-result>
    </div>

    <!-- Empty state -->
    <div v-else-if="isEmpty" class="empty-wrapper">
      <el-empty :description="emptyText || '暂无数据'">
        <el-button v-if="emptyActionText" type="primary" plain @click="$emit('empty-action')">
          {{ emptyActionText }}
        </el-button>
      </el-empty>
    </div>

    <!-- Normal content -->
    <template v-else>
      <el-alert
        class="data-state-warning"
        v-if="dataWarning"
        :title="dataWarning"
        type="warning"
        :closable="false"
        show-icon
      />
      <slot />
    </template>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { DATA_STATES } from '@/utils/dataState'

const props = defineProps({
  dataState: { type: Object, default: null },
  warningText: { type: String, default: '' },
  loading: { type: Boolean, default: false },
  error: { type: [String, Boolean], default: false },
  empty: { type: Boolean, default: false },
  rows: { type: Number, default: 4 },
  skeletonVariant: {
    type: String,
    default: 'rows',
    validator: (value) => ['rows', 'chart'].includes(value)
  },
  title: { type: String, default: '' },
  emptyText: { type: String, default: '' },
  emptyActionText: { type: String, default: '' }
})

defineEmits(['retry', 'empty-action'])

const permissionDenied = computed(() => props.dataState?.state === DATA_STATES.PERMISSION_DENIED)
const isLoading = computed(() =>
  props.dataState ? props.dataState.state === DATA_STATES.LOADING : props.loading
)
const hasError = computed(() =>
  props.dataState
    ? permissionDenied.value || props.dataState.state === DATA_STATES.ERROR
    : Boolean(props.error)
)
const isEmpty = computed(() =>
  props.dataState ? props.dataState.state === DATA_STATES.EMPTY : props.empty
)
const canRetry = computed(
  () => !permissionDenied.value && (props.dataState ? props.dataState.retryable === true : true)
)
const dataWarning = computed(() => {
  if (
    props.warningText &&
    [DATA_STATES.STALE, DATA_STATES.DEGRADED].includes(props.dataState?.state)
  )
    return props.warningText
  if (props.dataState?.isStale || props.dataState?.state === DATA_STATES.STALE)
    return '当前展示历史数据，尚未获取最新结果。'
  if (props.dataState?.state === DATA_STATES.DEGRADED) return '部分数据源不可用，当前结果不完整。'
  return ''
})

const errorMessage = computed(() => {
  if (permissionDenied.value) return '请联系管理员确认访问权限。'
  if (typeof props.error === 'string') return props.error
  return '请检查网络连接后重试'
})
</script>

<style scoped>
.load-error-placeholder {
  min-height: 120px;
}

.data-state-warning {
  margin-bottom: var(--space-4);
}

.skeleton-wrapper {
  padding: 20px;
}

.chart-skeleton {
  display: grid;
  gap: var(--space-4);
}

.chart-skeleton__header,
.chart-skeleton__footer {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.chart-skeleton__title {
  width: min(240px, 45%);
}

.chart-skeleton__control {
  width: 96px;
  margin-left: auto;
}

.chart-skeleton__plot {
  height: 280px;
  display: flex;
  align-items: end;
  gap: var(--space-3);
  padding: var(--space-5);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-hover);
}

.chart-skeleton__plot span {
  flex: 1;
  min-width: 8px;
  border-radius: var(--radius-xs) var(--radius-xs) 0 0;
  background: var(--color-border-base);
}

.chart-skeleton__footer :deep(.el-skeleton__item) {
  width: 30%;
}

@media (max-width: 768px) {
  .chart-skeleton__plot {
    height: 200px;
  }
}

.error-wrapper {
  padding: 24px 0;
}

.empty-wrapper {
  padding: 24px 0;
}
</style>
