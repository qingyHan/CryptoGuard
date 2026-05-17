<template>
  <DashboardPage />
</template>

<script setup>
// [L-W4] 重命名自 Dashboard_Optimized.vue；后者仅为兼容路径，可在确认无外部
// 引用后删除（router/index.js 已切到本文件）。
import DashboardPage from '@/features/dashboard/DashboardPage.vue'
</script>
