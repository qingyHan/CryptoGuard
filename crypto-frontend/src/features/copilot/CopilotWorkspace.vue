<template>
  <PageShell class="copilot-page-shell" body-class="copilot-page-body">
    <template #actions>
      <div class="copilot-governance">
        <span class="governance-dot" />
        <span>只读建议</span>
        <span class="governance-separator" />
        <span>证据约束</span>
      </div>
    </template>

    <div class="copilot-workspace-frame">
      <ChatPanel :key="contextRevision" :context="activeContext" />
    </div>
  </PageShell>
</template>

<script setup>
import { ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { PageShell } from '@/components/layout'
import ChatPanel from './components/ChatPanel.vue'
import {
  COPILOT_CONTEXT_KIND,
  copilotContextFromQuery,
  normalizeCopilotContext
} from './copilotContext'
import { useCopilotLaunchStore } from './stores/copilotLaunch'

defineOptions({ name: 'CopilotWorkspace' })

const route = useRoute()
const launchStore = useCopilotLaunchStore()
const contextRevision = ref(0)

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

watch(
  () => route.fullPath,
  () => {
    activeContext.value = resolveContext()
    contextRevision.value += 1
  }
)
</script>

<style scoped lang="scss">
.copilot-page-shell {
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

@media (max-width: 1024px) {
  .copilot-page-shell {
    height: auto;
    min-height: calc(100dvh - 64px);
  }

  .copilot-workspace-frame {
    min-height: 720px;
  }
}
</style>
