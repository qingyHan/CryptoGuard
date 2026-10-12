<template>
  <section class="ai-settings" aria-labelledby="ai-settings-title" :aria-busy="loading">
    <header>
      <h2 id="ai-settings-title">AI 与模型</h2>
      <el-button :loading="loading" @click="load">刷新状态</el-button>
    </header>
    <p v-if="loading" role="status">正在读取配置状态…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="snapshot">
      <p class="mode" role="status">
        {{
          snapshot.forcedOff
            ? '环境强制禁用模型调用'
            : snapshot.canAttemptLlm
              ? '配置齐备，尚未验证连接'
              : '模型配置不完整'
        }}
      </p>
      <dl>
        <div>
          <dt>配置来源</dt>
          <dd>进程启动配置 · 只读</dd>
        </div>
        <div>
          <dt>连接验证</dt>
          <dd>未验证</dd>
        </div>
        <div>
          <dt>证据能力验证</dt>
          <dd>未验证</dd>
        </div>
        <div>
          <dt>请求超时</dt>
          <dd>{{ snapshot.timeoutSeconds }} 秒</dd>
        </div>
        <div>
          <dt>最多重试</dt>
          <dd>{{ snapshot.maxRetries }} 次</dd>
        </div>
      </dl>
      <div v-for="provider in snapshot.providers" :key="provider.slot" class="provider">
        <h3>{{ provider.slot === 'primary' ? '主模型' : '备用模型' }}</h3>
        <ul>
          <li>接口地址：{{ provider.hasEndpoint ? '已配置' : '未配置' }}</li>
          <li>模型标识：{{ provider.hasModel ? '已配置' : '未配置' }}</li>
          <li>访问密钥：{{ provider.hasKey ? '已配置' : '未配置' }}</li>
        </ul>
      </div>
      <p>刷新只读取配置，不调用模型；配置齐备不代表服务可用或结论已通过证据验证。</p>
    </template>
  </section>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { getAiConfiguration } from '@/api/aiConfiguration'

const snapshot = ref(null)
const loading = ref(false)
const error = ref('')
let disposed = false
async function load() {
  if (loading.value || disposed) return
  loading.value = true
  snapshot.value = null
  error.value = ''
  try {
    const result = await getAiConfiguration()
    if (!disposed) snapshot.value = result
  } catch (failure) {
    if (!disposed) {
      const status = failure?.response?.status ?? failure?.status
      error.value =
        status === 401 || status === 403
          ? '无权读取模型配置，请重新确认账户权限。'
          : '配置状态暂不可用，请稍后刷新；当前无法判断模型配置。'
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
.ai-settings {
  max-width: 880px;
  margin-top: var(--space-5);
  padding: var(--space-5);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
  background: var(--color-bg-card);
}
header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
}
h2 {
  margin: 0;
  font-size: var(--text-md);
}
h3 {
  margin: 0;
  font-size: var(--text-sm);
}
p,
dl,
ul {
  font-size: var(--text-xs);
  line-height: 1.6;
}
p,
dt {
  color: var(--color-text-secondary);
}
.mode {
  color: var(--color-text-primary);
}
dl {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--space-4);
}
dd {
  margin: var(--space-1) 0 0;
}
.provider {
  padding: var(--space-3) 0;
  border-top: 1px solid var(--color-border-light);
}
ul {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-4);
  padding: 0;
  margin-bottom: 0;
  list-style: none;
}
[role='alert'] {
  color: var(--color-warning-text);
}
</style>
