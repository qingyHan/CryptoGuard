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
  background: #f5f7fa;
}

.content {
  text-align: center;
}

.code {
  font-size: 120px;
  font-weight: 700;
  color: #409eff;
  margin: 0;
  line-height: 1;
}

.message {
  font-size: 24px;
  color: #303133;
  margin: 16px 0 8px;
}

.hint {
  font-size: 14px;
  color: #909399;
  margin-bottom: 24px;
}
</style>
