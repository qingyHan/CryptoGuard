import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'

import App from './App.vue'
import router from './router'
import '@/assets/styles/global.css'

const app = createApp(App)
const pinia = createPinia()

if (import.meta.env.DEV) {
  app.config.warnHandler = (message) => {
    console.warn(`[Vue warn] ${message}`)
  }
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
