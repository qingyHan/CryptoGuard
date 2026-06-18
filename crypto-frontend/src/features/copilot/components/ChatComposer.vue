<template>
  <div class="chat-input-area">
    <div class="slash-suggestions" v-if="showSuggestions">
      <div class="suggestion-header">
        <el-icon><Cpu /></el-icon> 快捷风控协作指令集
      </div>
      <div
        v-for="sug in suggestions"
        :key="sug.cmd"
        class="suggestion-item"
        @click="$emit('select-suggestion', sug)"
      >
        <span class="cmd-text font-mono font-bold">{{ sug.cmd }}</span>
        <span class="cmd-desc">{{ sug.desc }}</span>
      </div>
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
          v-if="loading"
          type="danger"
          plain
          @click="$emit('stop')"
          class="send-btn"
        >
          ⏹️ 中止
        </el-button>
        <el-button
          v-else
          type="primary"
          @click="$emit('send')"
          class="send-btn"
        >
          发送指令
        </el-button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { Cpu } from '@element-plus/icons-vue'

const props = defineProps({
  modelValue: {
    type: String,
    default: ''
  },
  loading: {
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
  padding: 16px 24px 24px 24px;
  background: rgba(15, 23, 42, 0.45);
  border-top: 1px solid rgba(255, 255, 255, 0.05);
  position: relative;

  .input-form {
    background: rgba(15, 23, 42, 0.6);
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 12px;
    overflow: hidden;
    padding: 6px 12px;
    transition: all 0.3s ease;

    &:focus-within {
      border-color: rgba(139, 92, 246, 0.5);
      box-shadow: 0 0 12px rgba(139, 92, 246, 0.25);
    }
  }

  .chat-input-field {
    :deep(.el-textarea__inner) {
      background: transparent !important;
      border: none !important;
      box-shadow: none !important;
      color: #f1f5f9;
      font-size: 13px;
      padding: 6px 0;
      resize: none;
    }
  }

  .input-actions {
    display: flex;
    justify-content: space-between;
    align-items: center;
    border-top: 1px solid rgba(255, 255, 255, 0.04);
    padding-top: 6px;
    margin-top: 4px;

    .tips {
      font-size: 9px;
      color: #64748b;
    }

    .send-btn {
      background: linear-gradient(135deg, #8b5cf6, #c084fc);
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
  background: rgba(15, 23, 42, 0.95);
  border: 1px solid rgba(139, 92, 246, 0.3);
  border-radius: 12px;
  box-shadow: 0 -4px 20px rgba(0, 0, 0, 0.4);
  padding: 8px 0;
  margin-bottom: 8px;
  z-index: 10;
  backdrop-filter: blur(12px);

  .suggestion-header {
    font-size: 10px;
    color: #a78bfa;
    padding: 6px 12px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.05);
    margin-bottom: 4px;
    display: flex;
    align-items: center;
    gap: 6px;
    font-weight: 700;
  }

  .suggestion-item {
    padding: 8px 16px;
    cursor: pointer;
    display: flex;
    justify-content: space-between;
    align-items: center;
    transition: all 0.2s ease;

    &:hover {
      background: rgba(139, 92, 246, 0.15);
    }

    .cmd-text {
      color: #e879f9;
      font-size: 12px;
    }

    .cmd-desc {
      color: #94a3b8;
      font-size: 11px;
    }
  }
}
</style>
