<template>
  <el-config-provider :locale="locale">
    <div id="app" class="app-container">
      <router-view />
    </div>
  </el-config-provider>
</template>

<script setup>
import { provide, ref } from 'vue'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { THEME_KEY } from 'vue-echarts'
import { useTheme } from '@/composables/useTheme'

const locale = ref(zhCn)
const { chartThemeName } = useTheme()

provide(THEME_KEY, chartThemeName)
</script>

<style>
/* 仅保留尺寸链路：根节点铺满视口。
   reset / 字体 / 背景统一由 tokens.css + global.css 管理——
   此处不得再声明 font-family（历史上这里的系统字体栈曾覆盖 token 的 IBM Plex 意图）。 */
html,
body,
#app {
  width: 100%;
  height: 100%;
}

.app-container {
  width: 100%;
  height: 100%;
  background: var(--color-bg-page);
}
</style>
