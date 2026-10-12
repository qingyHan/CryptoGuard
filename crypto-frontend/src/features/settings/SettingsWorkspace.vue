<template>
  <PageShell>
    <section class="settings-section" aria-labelledby="appearance-title">
      <header>
        <h2 id="appearance-title">外观</h2>
        <span class="settings-scope">本浏览器偏好</span>
      </header>
      <div class="settings-row">
        <div>
          <h3>界面主题</h3>
          <p>立即应用于全部页面，不影响其他设备或用户账户。</p>
        </div>
        <ThemeSwitcher />
      </div>
      <p v-if="themeStorageError" class="settings-warning" role="status">
        浏览器无法保存偏好，当前主题仅在本次会话生效。
      </p>
    </section>
    <AiConfigurationPanel v-if="isAdmin" />
    <SystemConsolesPanel v-if="canReadConsoles" />
  </PageShell>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { fetchMe } from '@/api/auth'
import AiConfigurationPanel from './AiConfigurationPanel.vue'
import SystemConsolesPanel from './SystemConsolesPanel.vue'
import PageShell from '@/components/layout/PageShell.vue'
import ThemeSwitcher from '@/components/layout/ThemeSwitcher.vue'
import { useTheme } from '@/composables/useTheme'

const { themeStorageError } = useTheme()
const isAdmin = ref(false)
const canReadConsoles = ref(false)
let disposed = false
// 展示权限使用当前服务端身份；本地缓存不作为管理员配置入口的依据。
onMounted(async () => {
  try {
    const profile = await fetchMe()
    if (!disposed) {
      const roles = Array.isArray(profile?.roles) ? profile.roles : []
      isAdmin.value = roles.includes('ROLE_ADMIN')
      canReadConsoles.value = isAdmin.value || roles.includes('ROLE_OPS')
    }
  } catch {
    if (!disposed) {
      isAdmin.value = false
      canReadConsoles.value = false
    }
  }
})
onBeforeUnmount(() => {
  disposed = true
})
</script>

<style scoped>
.settings-section {
  max-width: 880px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
  background: var(--color-bg-card);
}
.settings-section header,
.settings-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-4);
  padding: var(--space-5);
}
.settings-section header {
  border-bottom: 1px solid var(--color-border-light);
}
h2,
h3,
p {
  margin: 0;
}
h2 {
  font-size: var(--text-md);
}
h3 {
  font-size: var(--text-sm);
  margin-bottom: var(--space-2);
}
p,
.settings-scope {
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
}
.settings-warning {
  padding: 0 var(--space-5) var(--space-5);
  color: var(--color-warning-text);
}
</style>
