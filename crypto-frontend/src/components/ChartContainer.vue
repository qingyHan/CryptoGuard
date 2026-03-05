<template>
  <div class="chart-container" :class="{ 'is-loading': loading, 'is-error': !!error, 'is-empty': isEmpty }">
    <!-- 标题栏 -->
    <div v-if="title || $slots.toolbar" class="chart-header">
      <h3 v-if="title" class="chart-title">{{ title }}</h3>
      <div v-if="subtitle" class="chart-subtitle">{{ subtitle }}</div>
      <div class="chart-toolbar">
        <slot name="toolbar" />
      </div>
    </div>

    <!-- 加载中 -->
    <div v-if="loading" class="chart-overlay chart-loading">
      <div class="spinner" />
      <span>{{ loadingText }}</span>
    </div>

    <!-- 错误 -->
    <div v-else-if="error" class="chart-overlay chart-error">
      <span class="error-icon">⚠</span>
      <p>{{ error }}</p>
      <button v-if="retryable" class="retry-btn" @click="$emit('retry')">重试</button>
    </div>

    <!-- 空状态 -->
    <div v-else-if="isEmpty" class="chart-overlay chart-empty">
      <span class="empty-icon">📊</span>
      <p>{{ emptyText }}</p>
    </div>

    <!-- 图表内容 -->
    <div
      v-show="!loading && !error && !isEmpty"
      ref="chartEl"
      class="chart-body"
      :style="{ height: height }"
    >
      <slot />
    </div>
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'

const props = defineProps({
  /** 标题 */
  title: { type: String, default: '' },
  /** 副标题 */
  subtitle: { type: String, default: '' },
  /** 是否加载中 */
  loading: { type: Boolean, default: false },
  /** 错误信息；有值时显示错误层 */
  error: { type: String, default: '' },
  /** 加载文案 */
  loadingText: { type: String, default: '数据加载中…' },
  /** 空状态文案 */
  emptyText: { type: String, default: '暂无数据' },
  /** 是否触发空状态（由父组件传入） */
  empty: { type: Boolean, default: false },
  /** 图表容器高度 */
  height: { type: String, default: '360px' },
  /** 是否显示重试按钮 */
  retryable: { type: Boolean, default: true },
})

defineEmits(['retry'])

const chartEl = ref(null)
const isEmpty = computed(() => props.empty)

defineExpose({ chartEl })
</script>

<style scoped>
.chart-container {
  position: relative;
  background: var(--bg-card, #1e2635);
  border: 1px solid var(--border-card, #2a3450);
  border-radius: 8px;
  padding: 16px;
  overflow: hidden;
}

.chart-header {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}

.chart-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary, #e2e8f0);
  flex: 1;
}

.chart-subtitle {
  font-size: 12px;
  color: var(--text-muted, #718096);
}

.chart-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
}

.chart-overlay {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  background: rgba(14, 20, 35, 0.85);
  border-radius: 8px;
  z-index: 10;
}

.chart-loading {
  color: var(--text-muted, #718096);
  font-size: 13px;
}

.spinner {
  width: 28px;
  height: 28px;
  border: 3px solid rgba(99, 179, 237, 0.25);
  border-top-color: #63b3ed;
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

.chart-error {
  color: var(--color-danger, #fc8181);
}

.error-icon {
  font-size: 24px;
}

.retry-btn {
  padding: 6px 16px;
  border: 1px solid currentColor;
  border-radius: 4px;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-size: 12px;
}

.retry-btn:hover {
  background: rgba(252, 129, 129, 0.15);
}

.chart-empty {
  color: var(--text-muted, #718096);
  font-size: 13px;
}

.empty-icon {
  font-size: 32px;
  opacity: 0.5;
}

.chart-body {
  min-height: 120px;
}
</style>
