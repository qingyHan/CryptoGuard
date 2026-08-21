<template>
  <el-dropdown trigger="click" placement="bottom-end" @command="setThemePreference">
    <button
      class="theme-switcher"
      type="button"
      :aria-label="`当前主题：${currentLabel}`"
      :title="`当前主题：${currentLabel}`"
    >
      <el-icon :size="17"><component :is="currentIcon" /></el-icon>
      <span class="theme-switcher__label">{{ currentLabel }}</span>
    </button>
    <template #dropdown>
      <el-dropdown-menu class="theme-menu">
        <el-dropdown-item
          v-for="option in options"
          :key="option.value"
          :command="option.value"
          :class="{ 'is-selected': themePreference === option.value }"
        >
          <el-icon><component :is="option.icon" /></el-icon>
          <span>{{ option.label }}</span>
          <span v-if="themePreference === option.value" class="theme-menu__marker">当前</span>
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>

<script setup>
import { computed } from 'vue'
import { Monitor, Moon, Sunny } from '@element-plus/icons-vue'
import { useTheme } from '@/composables/useTheme'

const { themePreference, resolvedTheme, setThemePreference } = useTheme()

const options = [
  { value: 'system', label: '跟随系统', icon: Monitor },
  { value: 'light', label: '浅色', icon: Sunny },
  { value: 'dark', label: '深色', icon: Moon }
]

const currentLabel = computed(() =>
  themePreference.value === 'system'
    ? `系统 · ${resolvedTheme.value === 'dark' ? '深色' : '浅色'}`
    : themePreference.value === 'dark'
      ? '深色'
      : '浅色'
)
const currentIcon = computed(() =>
  themePreference.value === 'system' ? Monitor : themePreference.value === 'dark' ? Moon : Sunny
)
</script>

<style scoped>
.theme-switcher {
  height: 34px;
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  padding: 0 var(--space-3);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-md);
  background: var(--color-bg-card);
  color: var(--color-text-secondary);
  font: inherit;
  font-size: var(--text-xs);
  cursor: pointer;
  transition:
    color var(--duration-fast) var(--ease-out),
    background var(--duration-fast) var(--ease-out),
    border-color var(--duration-fast) var(--ease-out);
}

.theme-switcher:hover {
  color: var(--color-text-primary);
  background: var(--color-bg-hover);
  border-color: var(--color-border-strong);
}

.theme-switcher__label {
  white-space: nowrap;
}

.theme-menu__marker {
  margin-left: auto;
  padding-left: var(--space-4);
  color: var(--color-text-tertiary);
  font-size: var(--text-xs);
}

@media (max-width: 1024px) {
  .theme-switcher__label {
    display: none;
  }
}

@media (max-width: 768px) {
  .theme-switcher {
    width: 44px;
    height: 44px;
    justify-content: center;
    padding: 0;
  }
}
</style>
