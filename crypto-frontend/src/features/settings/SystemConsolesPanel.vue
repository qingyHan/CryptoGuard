<template>
  <section class="console-panel" aria-labelledby="consoles-title" :aria-busy="loading">
    <header>
      <h2 id="consoles-title">系统控制台</h2>
      <el-button :loading="loading" @click="load">刷新目录</el-button>
    </header>
    <p v-if="loading" role="status">正在读取控制台目录…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <ul v-else>
      <li v-for="item in entries" :key="item.id">
        <div class="console-identity">
          <h3>{{ item.name }}</h3>
          <span>{{
            item.checkScope === 'NOT_CHECKED' ? '未接入健康探针' : '必需 Flink 作业检查'
          }}</span>
        </div>
        <div class="console-status">
          <strong>{{ labels[item.status] }}</strong
          ><time v-if="item.checkedAt" :datetime="new Date(item.checkedAt).toISOString()">{{
            new Date(item.checkedAt).toLocaleString()
          }}</time>
        </div>
        <a
          v-if="item.consoleUrl"
          :href="item.consoleUrl"
          target="_blank"
          rel="noopener noreferrer"
          :aria-label="'打开 ' + item.name + '（新标签页）'"
          >打开控制台 ↗</a
        >
        <span v-else>{{
          item.linkState === 'INVALID_CONFIGURATION' ? '入口配置无效' : '入口未配置'
        }}</span>
      </li>
    </ul>
    <p class="console-note">外部控制台使用独立权限；入口可打开不代表服务健康。</p>
  </section>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { getSystemConsoles } from '@/api/systemConsoles'
const entries = ref([])
const loading = ref(false)
const error = ref('')
const labels = {
  RUNNING: '必需作业运行中',
  STARTING: '启动中',
  FAILED: '作业失败',
  STOPPED: '已停止',
  DEGRADED: '部分降级',
  DISCONNECTED: '连接失败',
  ERROR: '检查失败',
  UNKNOWN: '未确认'
}
let disposed = false
async function load() {
  if (loading.value || disposed) return
  entries.value = []
  error.value = ''
  loading.value = true
  try {
    const data = await getSystemConsoles()
    if (!disposed) entries.value = data
  } catch (failure) {
    if (!disposed) {
      const status = failure?.response?.status ?? failure?.status
      error.value =
        status === 401 || status === 403
          ? '无权读取系统目录，请确认账户权限。'
          : '系统目录暂不可用，请稍后刷新。'
    }
  } finally {
    if (!disposed) loading.value = false
  }
}
onMounted(load)
onBeforeUnmount(() => {
  disposed = true
})
</script>

<style scoped>
.console-panel {
  max-width: 880px;
  margin-top: var(--space-5);
  padding: var(--space-5);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
  background: var(--color-bg-card);
}
header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}
h2 {
  font-size: var(--text-md);
  margin: 0;
}
h3 {
  font-size: var(--text-sm);
  margin: 0 0 var(--space-1);
}
ul {
  padding: 0;
  margin-bottom: 0;
  list-style: none;
}
li {
  display: grid;
  grid-template-columns: minmax(150px, 1fr) minmax(160px, 1fr) auto;
  gap: var(--space-4);
  align-items: center;
  padding: var(--space-4) 0;
  border-top: 1px solid var(--color-border-light);
  font-size: var(--text-xs);
}
.console-identity span,
time,
.console-note {
  color: var(--color-text-secondary);
  font-size: var(--text-xs);
}
time {
  display: block;
  margin-top: var(--space-1);
}
a {
  color: var(--color-brand-600);
  padding: var(--space-2);
}
a:focus-visible {
  outline: 2px solid var(--color-brand-500);
}
[role='alert'] {
  color: var(--color-warning-text);
}
@media (max-width: 640px) {
  li {
    grid-template-columns: 1fr;
    gap: var(--space-2);
  }
  a {
    justify-self: start;
  }
}
</style>
