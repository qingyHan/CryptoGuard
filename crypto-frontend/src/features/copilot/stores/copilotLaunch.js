import { defineStore } from 'pinia'
import { ref } from 'vue'
import { normalizeCopilotContext } from '../copilotContext'

/**
 * 仅保存下一次路由跳转的富上下文，避免把提示词和告警详情暴露在 URL。
 * 会话及消息仍由 Python Sidecar 持久化，本 store 不复制服务端状态。
 */
export const useCopilotLaunchStore = defineStore('copilot-launch', () => {
  const pendingContext = ref(null)

  const prepare = (context) => {
    pendingContext.value = normalizeCopilotContext(context)
    return pendingContext.value
  }

  const take = (fallbackContext) => {
    const fallback = normalizeCopilotContext(fallbackContext)
    const prepared = pendingContext.value
    pendingContext.value = null
    return prepared || fallback
  }

  return { pendingContext, prepare, take }
})
