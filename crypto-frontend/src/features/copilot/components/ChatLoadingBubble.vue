<template>
  <div class="message-wrapper is-agent">
    <div class="message-avatar">
      <el-icon class="spinning"><Cpu /></el-icon>
    </div>
    <div class="message-bubble-wrapper">
      <div class="message-bubble loading-bubble">
        <span class="pulse-text">{{ stage }}</span>
        <div class="dot-flashing"></div>
        <span class="elapsed-badge font-mono">{{ elapsed }}s</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { Cpu } from '@element-plus/icons-vue'

defineProps({
  stage: {
    type: String,
    default: ''
  },
  elapsed: {
    type: Number,
    default: 0
  }
})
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

.loading-bubble {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;

  .pulse-text {
    font-size: 12px;
    color: var(--color-cognition);
    animation: textPulse var(--duration-pulse) var(--ease-in-out) infinite;
  }

  .elapsed-badge {
    margin-left: auto;
    font-size: 10px;
    color: var(--color-text-secondary);
    background: var(--color-bg-hover);
    border-radius: var(--radius-full);
    padding: 2px 8px;
  }
}

.dot-flashing {
  position: relative;
  width: 6px;
  height: 6px;
  border-radius: 3px;
  background-color: var(--color-cognition);
  color: var(--color-cognition);
  animation: dotFlashing var(--duration-pulse-fast) var(--ease-linear) infinite;
  margin-left: 12px;
}

.spinning {
  animation: spin var(--duration-spin) var(--ease-linear) infinite;
}

@keyframes spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

@keyframes textPulse {
  0%,
  100% {
    opacity: 0.7;
  }
  50% {
    opacity: 1;
  }
}

@keyframes dotFlashing {
  0% {
    background-color: var(--color-cognition);
  }
  50%,
  100% {
    background-color: color-mix(in srgb, var(--color-cognition) 20%, transparent);
  }
}

.font-mono {
  font-family: var(--font-mono);
}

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
