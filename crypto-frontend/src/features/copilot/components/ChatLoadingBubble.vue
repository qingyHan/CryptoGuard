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
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid rgba(255, 255, 255, 0.08);
    display: flex;
    justify-content: center;
    align-items: center;
    color: #94a3b8;
    flex-shrink: 0;
    height: fit-content;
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

.loading-bubble {
  display: flex;
  align-items: center;
  gap: 12px;

  .pulse-text {
    font-size: 12px;
    color: #a78bfa;
    animation: textPulse 1.5s infinite ease-in-out;
  }

  .elapsed-badge {
    margin-left: auto;
    font-size: 10px;
    color: #64748b;
    background: rgba(148, 163, 184, 0.1);
    border-radius: 999px;
    padding: 2px 8px;
  }
}

.dot-flashing {
  position: relative;
  width: 6px;
  height: 6px;
  border-radius: 3px;
  background-color: #a78bfa;
  color: #a78bfa;
  animation: dotFlashing 1s infinite linear;
  margin-left: 12px;
}

.spinning {
  animation: spin 3s infinite linear;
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
    background-color: #a78bfa;
  }
  50%,
  100% {
    background-color: rgba(167, 139, 250, 0.2);
  }
}

.font-mono {
  font-family: monospace;
}
</style>
