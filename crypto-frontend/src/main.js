import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import { reportFrontendError } from '@/utils/errorReporter'
import { devWarn } from '@/utils/devLog'
import '@/assets/styles/global.css'

const app = createApp(App)
const pinia = createPinia()

if (import.meta.env.DEV) {
  app.config.warnHandler = (message) => {
    devWarn(`[Vue warn] ${message}`)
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
      filename: event.filename,
      lineno: event.lineno,
      colno: event.colno
    })
  })
  window.addEventListener('unhandledrejection', (event) => {
    reportFrontendError('unhandledrejection', event.reason)
  })
}

app.use(pinia)
app.use(router)

app.mount('#app')
