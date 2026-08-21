<template>
  <div class="message-wrapper" :class="message.sender === 'user' ? 'is-user' : 'is-agent'">
    <div class="message-avatar">
      <el-icon v-if="message.sender === 'user'"><User /></el-icon>
      <el-icon v-else><Cpu /></el-icon>
    </div>

    <div class="message-bubble-wrapper">
      <ChatStepTimeline
        v-if="message.steps && message.steps.length > 0"
        :steps="message.steps"
        :is-template-fallback="message.isTemplateFallback"
        :fallback-reason="message.fallbackReason"
        :grounded="inferredGrounded"
        :evidence-count="inferredEvidenceCount"
        :data-missing-reason="inferredDataMissingReason"
      />

      <div class="message-bubble">
        <div class="message-content" v-html="renderMarkdown(message.content)"></div>

        <div
          v-if="message.viewSpec && hasValidViewSpec(message.viewSpec)"
          class="inline-view-renderer"
        >
          <DynamicViewRenderer
            :type="getViewSpecType(message.viewSpec)"
            :title="getViewSpecTitle(message.viewSpec)"
            :symbol="symbol"
            :data="getViewSpecData(message.viewSpec)"
          />
        </div>
      </div>

      <div class="message-time font-mono">
        {{ formatTimeOnly(message.createdAt) }}
      </div>

      <div v-if="isAgentMessage" class="feedback-actions">
        <button type="button" class="feedback-action" @click="emitFeedback('HELPFUL')">有用</button>
        <button
          type="button"
          class="feedback-action is-negative"
          @click="emitFeedback('MISLEADING')"
        >
          误导
        </button>
        <button type="button" class="feedback-action is-adopted" @click="emitFeedback('ADOPTED')">
          采纳参考
        </button>
        <button type="button" class="feedback-action is-muted" @click="emitFeedback('IGNORED')">
          忽略
        </button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import dayjs from 'dayjs'
import { Cpu, User } from '@element-plus/icons-vue'
import { renderMarkdown } from '@/utils/markdown'
import DynamicViewRenderer from './DynamicViewRenderer.vue'
import ChatStepTimeline from './ChatStepTimeline.vue'

const props = defineProps({
  message: {
    type: Object,
    required: true
  },
  symbol: {
    type: String,
    default: 'BTC-USDT'
  }
})

const emit = defineEmits(['feedback'])

const PROJECT_EVIDENCE_ACTIONS = new Set([
  'query_kline',
  'query_alerts',
  'query_arbitrage_events',
  'query_ops_runtime',
  'query_dq_suspect_events',
  'query_funding_rate',
  'query_orderbook_snapshot',
  'fetch_onchain_near',
  'recall_similar_cases',
  'build_evidence_graph',
  'get_model_prediction',
  'compute_feature_snapshot'
])

const isAgentMessage = computed(() => props.message?.sender === 'agent')

const emitFeedback = (feedback) => {
  emit('feedback', {
    message: props.message,
    feedback,
    grounded: inferredGrounded.value,
    evidenceCount: inferredEvidenceCount.value,
    dataMissingReason: inferredDataMissingReason.value
  })
}

const inferredEvidenceCount = computed(() => {
  if (Number.isFinite(props.message.evidenceCount)) {
    return props.message.evidenceCount
  }
  return (props.message.steps || []).filter((step) => {
    if (!PROJECT_EVIDENCE_ACTIONS.has(step.action)) return false
    const observation = step.observation || ''
    return !String(observation).includes('"error"')
  }).length
})

const inferredGrounded = computed(() => {
  if (typeof props.message.grounded === 'boolean') {
    return props.message.grounded
  }
  return inferredEvidenceCount.value > 0
})

const inferredDataMissingReason = computed(() => {
  if (props.message.dataMissingReason) {
    return props.message.dataMissingReason
  }
  if (!inferredGrounded.value && props.message.isTemplateFallback) {
    return props.message.fallbackReason || 'missing_project_evidence'
  }
  return null
})

const parseViewSpec = (spec) => {
  try {
    return typeof spec === 'string' ? JSON.parse(spec) : spec
  } catch {
    return null
  }
}

const hasValidViewSpec = (spec) => {
  if (!spec || spec === '{}') return false
  const obj = parseViewSpec(spec)
  return !!obj?.type
}

const getViewSpecType = (spec) => {
  const obj = parseViewSpec(spec)
  return obj?.type || 'GENERIC'
}

const getViewSpecTitle = (spec) => {
  const obj = parseViewSpec(spec)
  return obj?.title || ''
}

const getViewSpecData = (spec) => {
  const obj = parseViewSpec(spec)
  return obj?.data || obj || spec
}

const formatTimeOnly = (timestamp) => {
  if (!timestamp) return '—'
  const date = dayjs(timestamp)
  return date.isValid() ? date.format('HH:mm:ss') : '—'
}
</script>

<style scoped lang="scss">
.message-wrapper {
  display: flex;
  gap: 16px;
  max-width: 80%;

  .message-avatar {
    width: 32px;
    height: 32px;
    border-radius: 50%;
    background: var(--color-bg-hover);
    border: 1px solid var(--color-border-base);
    display: flex;
    justify-content: center;
    align-items: center;
    color: var(--color-text-tertiary);
    flex-shrink: 0;
    height: fit-content;
  }

  &.is-user {
    align-self: flex-end;
    flex-direction: row-reverse;

    .message-avatar {
      background: var(--color-cognition-bg);
      border-color: var(--color-cognition-border);
      color: var(--color-cognition);
    }

    .message-bubble {
      background: var(--color-cognition-bg);
      border: 1px solid var(--color-cognition-border);
      color: var(--color-text-primary);
    }
  }

  &.is-agent {
    align-self: flex-start;

    .message-avatar {
      background: var(--color-cognition-bg);
      border-color: var(--color-cognition-border);
      color: var(--color-cognition);
    }

    .message-bubble {
      background: var(--color-bg-card);
      border: 1px solid var(--color-border-light);
      color: var(--color-text-secondary);
    }
  }
}

.message-bubble-wrapper {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
}

.message-bubble {
  border-radius: var(--radius-xl);
  padding: 12px 16px;
  font-size: 13px;
  line-height: 1.6;
  box-shadow: var(--shadow-xs);
  word-break: break-word;
}

.message-time {
  font-size: 9px;
  color: var(--color-text-secondary);
  align-self: flex-end;
  margin-right: 4px;
}

.feedback-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  align-self: flex-start;
}

.feedback-action {
  border: 1px solid color-mix(in srgb, var(--color-success) 30%, var(--color-border-base));
  background: var(--color-success-bg);
  color: var(--color-success);
  border-radius: var(--radius-lg);
  padding: 3px 8px;
  font-size: 11px;
  line-height: 1.4;
  cursor: pointer;
}

.feedback-action:hover {
  border-color: var(--color-success);
  background: color-mix(in srgb, var(--color-success) 18%, var(--color-bg-card));
}

.feedback-action.is-negative {
  border-color: color-mix(in srgb, var(--color-danger) 30%, var(--color-border-base));
  background: var(--color-danger-bg);
  color: var(--color-danger);
}

.feedback-action.is-negative:hover {
  border-color: var(--color-danger);
  background: color-mix(in srgb, var(--color-danger) 18%, var(--color-bg-card));
}

.feedback-action.is-adopted {
  border-color: color-mix(in srgb, var(--color-brand-500) 30%, var(--color-border-base));
  background: color-mix(in srgb, var(--color-brand-500) 10%, var(--color-bg-card));
  color: var(--color-accent-text);
}

.feedback-action.is-adopted:hover {
  border-color: var(--color-brand-500);
  background: color-mix(in srgb, var(--color-brand-500) 18%, var(--color-bg-card));
}

.feedback-action.is-muted {
  border-color: var(--color-border-base);
  background: var(--color-bg-hover);
  color: var(--color-text-secondary);
}

.feedback-action.is-muted:hover {
  border-color: var(--color-border-strong);
  background: var(--color-bg-elevated);
}

.is-user .message-time {
  align-self: flex-start;
  margin-left: 4px;
}

.message-content {
  :deep(h1),
  :deep(h2),
  :deep(h3),
  :deep(h4),
  :deep(h5),
  :deep(h6) {
    font-weight: 700;
    color: var(--color-cognition);
    margin: 10px 0 6px 0;
    line-height: 1.3;
  }
  :deep(h1) {
    font-size: 16px;
  }
  :deep(h2) {
    font-size: 14px;
  }
  :deep(h3),
  :deep(h4) {
    font-size: 13px;
    color: var(--color-cognition);
  }
  :deep(h5),
  :deep(h6) {
    font-size: 12px;
    color: var(--color-cognition);
  }

  :deep(p) {
    margin: 6px 0;
  }
  :deep(strong) {
    color: var(--color-cognition);
  }
  :deep(em) {
    color: var(--color-text-secondary);
  }
  :deep(a) {
    color: var(--color-brand-500);
    text-decoration: none;
    &:hover {
      text-decoration: underline;
    }
  }

  :deep(ul),
  :deep(ol) {
    margin: 6px 0;
    padding-left: 20px;
  }
  :deep(ul) {
    list-style-type: square;
  }
  :deep(ol) {
    list-style-type: decimal;
  }
  :deep(li) {
    margin-bottom: 4px;
  }

  :deep(code) {
    background: var(--color-bg-hover);
    border: 1px solid var(--color-border-light);
    border-radius: var(--radius-sm);
    padding: 1px 5px;
    color: var(--color-cognition);
    font-family: var(--font-code);
    font-size: 11px;
  }

  :deep(pre) {
    background: var(--color-bg-hover);
    border: 1px solid var(--color-border-light);
    border-radius: var(--radius-lg);
    padding: 10px 12px;
    overflow-x: auto;
    margin: 8px 0;

    code {
      background: transparent;
      border: none;
      padding: 0;
      color: var(--color-success);
      font-size: 11px;
      line-height: 1.5;
    }
  }

  :deep(blockquote) {
    margin: 6px 0;
    padding: 4px 0 4px 10px;
    border-left: 3px solid var(--color-cognition-border);
    color: var(--color-text-tertiary);
    font-style: italic;
  }

  :deep(table) {
    border-collapse: collapse;
    margin: 8px 0;
    width: 100%;
    font-size: 11px;
  }
  :deep(th),
  :deep(td) {
    border: 1px solid var(--color-border-base);
    padding: 5px 8px;
    text-align: left;
  }
  :deep(th) {
    background: var(--color-cognition-bg);
    color: var(--color-text-primary);
    font-weight: 700;
  }

  :deep(hr) {
    border: none;
    border-top: 1px solid var(--color-border-base);
    margin: 10px 0;
  }
}

.inline-view-renderer {
  margin-top: 10px;
}

.font-mono {
  font-family: var(--font-mono);
}
</style>
