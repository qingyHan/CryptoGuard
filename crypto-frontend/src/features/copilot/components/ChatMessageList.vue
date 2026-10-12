<template>
  <div class="chat-messages-area" ref="containerRef">
    <ChatWelcomePanel
      v-if="messages.length === 0"
      :quick-commands="quickCommands"
      @apply-command="$emit('apply-command', $event)"
    />

    <ChatMessageBubble
      v-for="msg in messages"
      :key="msg.messageId"
      :message="msg"
      :symbol="symbol"
      @feedback="$emit('feedback', $event)"
    />

    <ChatLoadingBubble v-if="loading" :stage="loadingStage" :elapsed="loadingElapsed" />
  </div>
</template>

<script setup>
import { nextTick, ref } from 'vue'
import ChatWelcomePanel from './ChatWelcomePanel.vue'
import ChatMessageBubble from './ChatMessageBubble.vue'
import ChatLoadingBubble from './ChatLoadingBubble.vue'

defineProps({
  messages: {
    type: Array,
    default: () => []
  },
  loading: {
    type: Boolean,
    default: false
  },
  loadingStage: {
    type: String,
    default: ''
  },
  loadingElapsed: {
    type: Number,
    default: 0
  },
  symbol: {
    type: String,
    default: ''
  },
  quickCommands: {
    type: Array,
    default: () => []
  }
})

defineEmits(['apply-command', 'feedback'])

const containerRef = ref(null)

const scrollToBottom = () =>
  nextTick(() => {
    if (containerRef.value) {
      containerRef.value.scrollTop = containerRef.value.scrollHeight
    }
  })

defineExpose({ scrollToBottom })
</script>

<style scoped lang="scss">
.chat-messages-area {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: var(--space-3);
  container: chat-messages / inline-size;
  display: flex;
  flex-direction: column;
  gap: 20px;
  scroll-behavior: smooth;
}
</style>
