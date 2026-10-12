import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import { reportFrontendError } from '@/utils/errorReporter'
import { devWarn } from '@/utils/devLog'
import { registerChartThemes } from '@/assets/styles/chartTheme'
import { initializeTheme } from '@/composables/useTheme'
import { observeBrowserSession } from '@/api/auth'
import '@fontsource-variable/ibm-plex-sans/wght.css'
import '@fontsource/ibm-plex-serif/latin-500.css'
import '@fontsource/ibm-plex-serif/latin-600.css'
import '@fontsource/ibm-plex-serif/latin-700.css'
import '@fontsource/ibm-plex-mono/latin-400.css'
import '@fontsource/ibm-plex-mono/latin-500.css'
import '@fontsource/ibm-plex-mono/latin-600.css'
import '@fontsource-variable/jetbrains-mono/wght.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
// Programmatic services are imported directly from Element Plus, so the component
// resolver cannot inject their styles. Keep these global to prevent bare, unpositioned
// messages / confirmations / notifications in both development and production builds.
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import 'element-plus/theme-chalk/el-notification.css'
import '@/assets/styles/global.css'

registerChartThemes()
initializeTheme()

const app = createApp(App)
const pinia = createPinia()

if (import.meta.env.DEV) {
  app.config.warnHandler = (message) => {
    devWarn(`[Vue warn] ${message}`)
  }
}

// 全局错误兜底：Vue 内异常、未捕获 promise rejection、window onerror 统一收敛。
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

const stopSessionObserver = observeBrowserSession((reason) => {
  // 卸载先清空私有视图并停止流/订阅，再整页导航以销毁 Pinia 与模块内旧状态。
  app.unmount()
  window.location.replace(`/login?reason=${reason}`)
})
if (import.meta.hot) import.meta.hot.dispose(stopSessionObserver)
