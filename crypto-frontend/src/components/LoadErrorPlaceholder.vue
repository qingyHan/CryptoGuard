<template>
  <div class="load-error-placeholder">
    <!-- Skeleton loading state -->
    <div
      v-if="loading"
      class="skeleton-wrapper"
    >
      <el-skeleton
        :rows="rows"
        animated
      />
    </div>

    <!-- Error state with retry -->
    <div
      v-else-if="error"
      class="error-wrapper"
    >
      <el-result
        icon="warning"
        :title="title || '数据加载失败'"
        :sub-title="errorMessage"
      >
        <template #extra>
          <el-button
            type="primary"
            @click="$emit('retry')"
          >
            重新加载
          </el-button>
        </template>
      </el-result>
    </div>

    <!-- Empty state -->
    <div
      v-else-if="empty"
      class="empty-wrapper"
    >
      <el-empty :description="emptyText || '暂无数据'" />
    </div>

    <!-- Normal content -->
    <slot v-else />
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  loading: { type: Boolean, default: false },
  error: { type: [String, Boolean], default: false },
  empty: { type: Boolean, default: false },
  rows: { type: Number, default: 4 },
  title: { type: String, default: '' },
  emptyText: { type: String, default: '' }
})

defineEmits(['retry'])

const errorMessage = computed(() => {
  if (typeof props.error === 'string') return props.error
  return '请检查网络连接后重试'
})
</script>

<style scoped>
.load-error-placeholder {
  min-height: 120px;
}

.skeleton-wrapper {
  padding: 20px;
}

.error-wrapper {
  padding: 24px 0;
}

.empty-wrapper {
  padding: 24px 0;
}
</style>
