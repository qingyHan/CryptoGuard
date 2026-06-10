import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'

import App from './App.vue'
import router from './router'
import { reportFrontendError } from '@/utils/errorReporter'
import '@/assets/styles/global.css'

const app = createApp(App)
const pinia = createPinia()

if (import.meta.env.DEV) {
  app.config.warnHandler = (message) => {
    console.warn(`[Vue warn] ${message}`)
  }
}

// [H-W9] 全局错误兜底：Vue 内异常、未捕获 promise rejection、window onerror 统一收敛。
// 上报通道实现见 @/utils/errorReporter（去重/节流 + 有界缓冲 + Sentry/beacon 可插拔下游，
// 默认不外发任何数据）。

app.config.errorHandler = (err, instance, info) => {
  reportFrontendError('vue', err, info)
}

if (typeof window !== 'undefined') {
  window.addEventListener('error', (event) => {
    reportFrontendError('window.onerror', event.error || event.message, {
      filename: event.filename, lineno: event.lineno, colno: event.colno
    })
  })
  window.addEventListener('unhandledrejection', (event) => {
    reportFrontendError('unhandledrejection', event.reason)
  })
}

// 显式安装 ElementPlus 和样式，确保弹窗正常
app.use(ElementPlus)
app.use(pinia)
app.use(router)

// 全局注册图标
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.mount('#app')
