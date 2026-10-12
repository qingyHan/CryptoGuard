<template>
  <PageShell
    ref="shell"
    class="copilot-page-shell"
    :class="{ 'is-docked': docked, 'is-minimized': docked && (minimized || !dockAvailable) }"
    :style="{ '--copilot-dock-width': `${dockWidth}px` }"
    title="智能研判"
    description="只读证据研判工作台"
    body-class="copilot-page-body"
    :data-state="copilotDataState.state"
    :aria-busy="copilotDataState.state === DATA_STATES.LOADING"
  >
    <template #actions>
      <el-button v-if="docked" ref="expandButton" @click="router.push({ name: 'Copilot' })"
        >全屏展开</el-button
      >
      <el-button
        v-if="docked && dockAvailable"
        class="dock-toggle"
        :aria-expanded="!minimized"
        aria-controls="copilot-shared-conversation"
        @click="minimized = !minimized"
        >{{ minimized ? '打开' : '收起' }}</el-button
      >
      <div class="copilot-governance">
        <span class="governance-dot" />
        <span>只读建议</span>
        <span class="governance-separator" />
        <span>证据约束</span>
      </div>
    </template>

    <label v-if="docked && conversationVisible" class="dock-width-control">
      侧栏宽度
      <input v-model.number="dockWidth" type="range" min="400" max="480" step="10" />
      <output>{{ dockWidth }}px</output>
    </label>
    <div v-if="pendingContext" v-show="conversationVisible" role="status" class="pending-context">
      新的研判上下文：{{ pendingContext.label }}。当前会话保持不变。
      <el-button :disabled="busy" @click="acceptContext">新建并使用</el-button>
      <el-button @click="pendingContext = null">忽略</el-button>
    </div>
    <div
      id="copilot-shared-conversation"
      ref="conversation"
      v-show="conversationVisible"
      tabindex="-1"
      class="copilot-workspace-frame"
    >
      <ChatPanel
        :key="contextRevision"
        :docked="docked"
        :context="activeContext"
        @data-state-change="copilotDataState = $event"
        @busy-change="busy = $event"
      />
    </div>
  </PageShell>
</template>

<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { PageShell } from '@/components/layout'
import ChatPanel from './components/ChatPanel.vue'
import {
  COPILOT_CONTEXT_KIND,
  copilotContextFromQuery,
  normalizeCopilotContext
} from './copilotContext'
import { useCopilotLaunchStore } from './stores/copilotLaunch'
import { createDataState, DATA_STATES } from '@/utils/dataState'

defineOptions({ name: 'CopilotWorkspace' })
const props = defineProps({
  docked: { type: Boolean, default: false },
  dockAvailable: { type: Boolean, default: true }
})

const route = useRoute()
const router = useRouter()
const minimized = ref(true)
const dockWidth = ref(440)
const shell = ref(null)
const expandButton = ref(null)
const conversation = ref(null)
const conversationVisible = computed(
  () => !props.docked || (props.dockAvailable && !minimized.value)
)

watch([() => props.dockAvailable, () => props.docked], async ([available, docked]) => {
  const root = shell.value?.$el
  // 仅在助手原本持有焦点时恢复；用户正在操作主页面时不抢焦点。
  if (!root?.contains(document.activeElement)) return
  if (docked && !available) {
    await nextTick()
    const button = expandButton.value?.$el ?? expandButton.value
    button?.focus()
  } else if (!docked) {
    await nextTick()
    conversation.value?.focus()
  }
})
const busy = ref(false)
const pendingContext = ref(null)
const launchStore = useCopilotLaunchStore()
const contextRevision = ref(0)
const copilotDataState = ref(createDataState({ state: DATA_STATES.LOADING }))

const defaultContextLabel = (context) => {
  const labels = {
    [COPILOT_CONTEXT_KIND.ALERT]: '来自预警研判',
    [COPILOT_CONTEXT_KIND.MARKET]: '来自行情中心',
    [COPILOT_CONTEXT_KIND.ARBITRAGE]: '来自套利监控',
    [COPILOT_CONTEXT_KIND.DATA_QUALITY]: '来自质量隔离台',
    [COPILOT_CONTEXT_KIND.OPERATIONS]: '来自运行总览',
    [COPILOT_CONTEXT_KIND.ANALYSIS]: '来自深度分析'
  }
  return labels[context.kind] || '全局智能研判'
}

const resolveContext = () => {
  const context = launchStore.take(copilotContextFromQuery(route.query))
  return normalizeCopilotContext({
    ...context,
    label: context.label || defaultContextLabel(context)
  })
}

const activeContext = ref(resolveContext())
const acceptContext = () => {
  if (busy.value || !pendingContext.value) return
  activeContext.value = pendingContext.value
  pendingContext.value = null
  contextRevision.value += 1
}

watch([() => route.fullPath, () => launchStore.pendingContext], () => {
  // 业务页导航与展开不能重建聊天；仅新的显式启动上下文进入待确认状态。
  if (route.name === 'Copilot' && launchStore.pendingContext) {
    pendingContext.value = resolveContext()
    minimized.value = false
  }
})
</script>

<style scoped lang="scss">
.copilot-page-shell.is-docked {
  flex: 0 0 var(--copilot-dock-width);
  width: var(--copilot-dock-width);
  height: 100%;
  min-height: 0;
  overflow: auto;
  border-left: 1px solid var(--color-border-light);
  background: var(--color-bg-card);
  animation: none;
}
.copilot-page-shell.is-minimized {
  position: fixed;
  right: var(--space-4);
  bottom: var(--space-4);
  width: auto;
  max-width: calc(100vw - 32px);
  height: auto;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-lg);
  z-index: var(--z-fixed);
}
.is-docked :deep(.page-header__description),
.is-docked .copilot-governance {
  display: none;
}
.is-minimized :deep(.page-header) {
  margin: 0;
  padding: 0;
  border: 0;
}
.dock-width-control {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-secondary);
  font-size: var(--text-xs);
}
.dock-width-control input {
  flex: 1;
  min-width: 0;
  accent-color: var(--color-brand-500);
}
.dock-width-control output {
  font-variant-numeric: tabular-nums;
}
.is-docked .copilot-workspace-frame {
  min-height: 0;
}
.pending-context {
  padding: var(--space-2);
  font-size: var(--text-xs);
}
.copilot-page-shell {
  width: 100%;
  min-width: 0;
  overflow: auto;
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: var(--space-4);
}

:deep(.copilot-page-body) {
  flex: 1;
  min-height: 0;
}

:deep(.page-header) {
  flex: 0 0 auto;
  margin-bottom: var(--space-3);
  padding-bottom: var(--space-3);
}

:deep(.page-header__description) {
  margin-top: var(--space-1);
}

.copilot-workspace-frame {
  flex: 1;
  min-height: 0;
}

.copilot-governance {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  min-height: 32px;
  padding: 0 var(--space-3);
  border: 1px solid var(--color-cognition-border);
  border-radius: var(--radius-full);
  color: var(--color-text-secondary);
  background: var(--color-cognition-bg);
  font-size: var(--text-xs);
  font-weight: var(--font-weight-semibold);
}

.governance-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--color-cognition);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--color-cognition) 16%, transparent);
}

.governance-separator {
  width: 1px;
  height: 12px;
  background: var(--color-cognition-border);
}
</style>
