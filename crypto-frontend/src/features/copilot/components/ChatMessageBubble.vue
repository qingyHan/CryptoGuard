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
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid rgba(255, 255, 255, 0.08);
    display: flex;
    justify-content: center;
    align-items: center;
    color: #94a3b8;
    flex-shrink: 0;
    height: fit-content;
  }

  &.is-user {
    align-self: flex-end;
    flex-direction: row-reverse;

    .message-avatar {
      background: rgba(139, 92, 246, 0.15);
      border-color: rgba(139, 92, 246, 0.3);
      color: #c084fc;
    }

    .message-bubble {
      background: linear-gradient(135deg, rgba(139, 92, 246, 0.25), rgba(192, 132, 252, 0.15));
      border: 1px solid rgba(139, 92, 246, 0.3);
      color: #f8fafc;
    }
  }

  &.is-agent {
    align-self: flex-start;

    .message-avatar {
      background: rgba(167, 139, 250, 0.1);
      border-color: rgba(167, 139, 250, 0.25);
      color: #a78bfa;
    }

    .message-bubble {
      background: rgba(30, 41, 59, 0.45);
      border: 1px solid rgba(255, 255, 255, 0.05);
      color: #cbd5e1;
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
  border-radius: 12px;
  padding: 12px 16px;
  font-size: 13px;
  line-height: 1.6;
  box-shadow: 0 4px 15px rgba(0, 0, 0, 0.1);
  word-break: break-word;
}

.message-time {
  font-size: 9px;
  color: #64748b;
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
  border: 1px solid rgba(34, 197, 94, 0.24);
  background: rgba(34, 197, 94, 0.08);
  color: #86efac;
  border-radius: 8px;
  padding: 3px 8px;
  font-size: 11px;
  line-height: 1.4;
  cursor: pointer;
}

.feedback-action:hover {
  border-color: rgba(34, 197, 94, 0.46);
  background: rgba(34, 197, 94, 0.14);
}

.feedback-action.is-negative {
  border-color: rgba(248, 113, 113, 0.24);
  background: rgba(248, 113, 113, 0.08);
  color: #fca5a5;
}

.feedback-action.is-negative:hover {
  border-color: rgba(248, 113, 113, 0.46);
  background: rgba(248, 113, 113, 0.14);
}

.feedback-action.is-adopted {
  border-color: rgba(96, 165, 250, 0.24);
  background: rgba(96, 165, 250, 0.08);
  color: #93c5fd;
}

.feedback-action.is-adopted:hover {
  border-color: rgba(96, 165, 250, 0.46);
  background: rgba(96, 165, 250, 0.14);
}

.feedback-action.is-muted {
  border-color: rgba(148, 163, 184, 0.24);
  background: rgba(148, 163, 184, 0.08);
  color: #cbd5e1;
}

.feedback-action.is-muted:hover {
  border-color: rgba(148, 163, 184, 0.46);
  background: rgba(148, 163, 184, 0.14);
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
    color: #e879f9;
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
    color: #c084fc;
  }
  :deep(h5),
  :deep(h6) {
    font-size: 12px;
    color: #c084fc;
  }

  :deep(p) {
    margin: 6px 0;
  }
  :deep(strong) {
    color: #a78bfa;
    text-shadow: 0 0 6px rgba(167, 139, 250, 0.4);
  }
  :deep(em) {
    color: #cbd5e1;
  }
  :deep(a) {
    color: #60a5fa;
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
    background: rgba(15, 23, 42, 0.5);
    border: 1px solid rgba(255, 255, 255, 0.06);
    border-radius: 4px;
    padding: 1px 5px;
    color: #f472b6;
    font-family: monospace;
    font-size: 11px;
  }

  :deep(pre) {
    background: rgba(15, 23, 42, 0.85);
    border: 1px solid rgba(255, 255, 255, 0.06);
    border-radius: 8px;
    padding: 10px 12px;
    overflow-x: auto;
    margin: 8px 0;

    code {
      background: transparent;
      border: none;
      padding: 0;
      color: #34d399;
      font-size: 11px;
      line-height: 1.5;
    }
  }

  :deep(blockquote) {
    margin: 6px 0;
    padding: 4px 0 4px 10px;
    border-left: 3px solid rgba(139, 92, 246, 0.4);
    color: #94a3b8;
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
    border: 1px solid rgba(255, 255, 255, 0.08);
    padding: 5px 8px;
    text-align: left;
  }
  :deep(th) {
    background: rgba(139, 92, 246, 0.12);
    color: #e2e8f0;
    font-weight: 700;
  }

  :deep(hr) {
    border: none;
    border-top: 1px solid rgba(255, 255, 255, 0.08);
    margin: 10px 0;
  }
}

.inline-view-renderer {
  margin-top: 10px;
}

.font-mono {
  font-family: monospace;
}
</style>
