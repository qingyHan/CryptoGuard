<template>
  <div class="chat-input-area">
    <div class="slash-suggestions" v-if="showSuggestions">
      <div class="suggestion-header">
        <el-icon><Cpu /></el-icon> 快捷风控协作指令集
      </div>
      <button
        v-for="sug in suggestions"
        :key="sug.cmd"
        type="button"
        class="suggestion-item"
        @click="$emit('select-suggestion', sug)"
      >
        <span class="cmd-text font-mono font-bold">{{ sug.cmd }}</span>
        <span class="cmd-desc">{{ sug.desc }}</span>
      </button>
    </div>

    <div class="input-form">
      <el-input
        v-model="draft"
        type="textarea"
        :rows="3"
        placeholder="输入消息，键入 '/' 触发快捷风控编译与反事实实验指令..."
        @keydown.enter.exact.prevent="$emit('send')"
        @input="handleInput"
        class="chat-input-field"
      />
      <div class="input-actions">
        <span class="tips font-mono">Enter 发送 · Shift+Enter 换行</span>
        <el-button
          v-if="loading && canStop"
          type="danger"
          plain
          :icon="VideoPause"
          class="send-btn"
          @click="$emit('stop')"
        >
          停止接收
        </el-button>
        <el-button
          v-else
          type="primary"
          :disabled="loading"
          @click="$emit('send')"
          class="send-btn"
        >
          {{ loading ? '加载历史中' : '发送指令' }}
        </el-button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { Cpu, VideoPause } from '@element-plus/icons-vue'

const props = defineProps({
  modelValue: {
    type: String,
    default: ''
  },
  loading: {
    type: Boolean,
    default: false
  },
  canStop: {
    type: Boolean,
    default: false
  },
  showSuggestions: {
    type: Boolean,
    default: false
  },
  suggestions: {
    type: Array,
    default: () => []
  }
})

const emit = defineEmits(['update:modelValue', 'input', 'send', 'stop', 'select-suggestion'])

const draft = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value)
})

const handleInput = (value) => {
  emit('input', value)
}
</script>

<style scoped lang="scss">
.chat-input-area {
  flex: 0 0 auto;
  padding: 16px 24px 24px 24px;
  background: var(--color-bg-card);
  border-top: 1px solid var(--color-border-light);
  position: relative;

  .input-form {
    background: var(--color-bg-hover);
    border: 1px solid var(--color-border-base);
    border-radius: var(--radius-xl);
    overflow: hidden;
    padding: 6px 12px;
    transition: all var(--duration-slow) ease;

    &:focus-within {
      border-color: var(--color-cognition-border);
      box-shadow: 0 0 0 2px color-mix(in srgb, var(--color-cognition) 16%, transparent);
    }
  }

  .chat-input-field {
    :deep(.el-textarea__inner) {
      background: transparent;
      border: none;
      box-shadow: none;
      color: var(--color-text-primary);
      font-size: 13px;
      padding: 6px 0;
      resize: none;
    }
  }

  .input-actions {
    display: flex;
    justify-content: space-between;
    align-items: center;
    border-top: 1px solid var(--color-border-light);
    padding-top: 6px;
    margin-top: 4px;

    .tips {
      font-size: 9px;
      color: var(--color-text-secondary);
    }

    .send-btn {
      background: var(--color-cognition-solid);
      border: none;
      font-weight: 700;
      height: 28px;
      padding: 0 12px;
      font-size: 11px;
    }
  }
}

.slash-suggestions {
  position: absolute;
  bottom: 100%;
  left: 24px;
  right: 24px;
  background: var(--color-bg-elevated);
  border: 1px solid var(--color-cognition-border);
  border-radius: var(--radius-xl);
  box-shadow: var(--shadow-lg);
  padding: 8px 0;
  margin-bottom: 8px;
  z-index: 10;

  .suggestion-header {
    font-size: 10px;
    color: var(--color-cognition);
    padding: 6px 12px;
    border-bottom: 1px solid var(--color-border-light);
    margin-bottom: 4px;
    display: flex;
    align-items: center;
    gap: 6px;
    font-weight: 700;
  }

  .suggestion-item {
    width: 100%;
    padding: 8px 16px;
    border: 0;
    background: transparent;
    cursor: pointer;
    display: flex;
    justify-content: space-between;
    align-items: center;
    color: inherit;
    font: inherit;
    text-align: left;
    transition: all var(--duration-base) ease;

    &:hover {
      background: var(--color-cognition-bg);
    }

    .cmd-text {
      color: var(--color-cognition);
      font-size: 12px;
    }

    .cmd-desc {
      color: var(--color-text-tertiary);
      font-size: 11px;
    }
  }
}
</style>
