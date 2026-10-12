<template>
  <div
    class="message-wrapper"
    :class="message.sender === 'user' ? 'is-user' : 'is-agent'"
    role="article"
    :aria-label="message.sender === 'user' ? '用户消息' : '研判回答'"
  >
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
        :grounded="reportedGrounded"
        :evidence-count="reportedEvidenceCount"
        :data-missing-reason="reportedDataMissingReason"
      />

      <div class="message-bubble">
        <div class="message-content" v-html="renderMarkdown(message.content)"></div>
        <p v-if="message.truncated" role="status" class="message-content">
          本次流式结果未完整展示，部分步骤或图表已省略。请从历史会话重新读取完整记录；这不表示没有证据。
        </p>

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

const isAgentMessage = computed(() => props.message?.sender === 'agent')

const emitFeedback = (feedback) => {
  emit('feedback', {
    message: props.message,
    feedback,
    grounded: reportedGrounded.value,
    evidenceCount: reportedEvidenceCount.value,
    dataMissingReason: reportedDataMissingReason.value
  })
}

const reportedEvidenceCount = computed(() => {
  if (Number.isFinite(props.message.evidenceCount)) {
    return props.message.evidenceCount
  }
  // 工具执行不等于证据通过资格校验，旧消息缺失摘要时保留未知。
  return null
})

const reportedGrounded = computed(() => {
  if (typeof props.message.grounded === 'boolean') {
    return props.message.grounded
  }
  return null
})

const reportedDataMissingReason = computed(() => {
  if (props.message.dataMissingReason) {
    return props.message.dataMissingReason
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
    width: 100%;
    max-width: 960px;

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
  min-width: 0;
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
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  align-self: flex-start;
}

.feedback-action {
  flex: 0 0 auto;
  min-height: 44px;
  white-space: nowrap;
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

/* 使用消息容器而非浏览器宽度，停靠栏与手机共享同一紧凑规则。 */
@container chat-messages (max-width: 600px) {
  .message-wrapper {
    max-width: 100%;
    gap: 0;
  }
  .message-wrapper .message-avatar {
    display: none;
  }
  .message-bubble {
    padding: var(--space-2);
  }
}
</style>
