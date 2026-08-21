<template>
  <div class="not-found">
    <div class="content">
      <h1 class="code">404</h1>
      <p class="message">页面不存在</p>
      <p class="hint">您访问的页面可能已被移除或地址有误</p>
      <el-button type="primary" @click="goHome">返回首页</el-button>
    </div>
  </div>
</template>

<script setup>
import { useRouter } from 'vue-router'

const router = useRouter()
const goHome = () => router.replace('/dashboard')
</script>

<style scoped>
.not-found {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: var(--space-6);
  background: var(--color-bg-page);
}

.content {
  text-align: center;
  padding: var(--space-8);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-xl);
  background: var(--color-bg-card);
}

.code {
  font-size: 120px;
  font-family: var(--font-display);
  font-weight: var(--font-weight-bold);
  color: var(--color-brand-500);
  margin: 0;
  line-height: 1;
}

.message {
  font-size: 24px;
  color: var(--color-text-primary);
  margin: 16px 0 8px;
}

.hint {
  font-size: 14px;
  color: var(--color-text-tertiary);
  margin-bottom: 24px;
}
</style>
