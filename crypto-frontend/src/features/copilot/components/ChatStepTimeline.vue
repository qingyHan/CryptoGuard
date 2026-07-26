<template>
  <div v-if="steps.length > 0" class="react-accordion-container">
    <div class="agent-evidence-strip">
      <span class="evidence-pill">{{ steps.length }} steps</span>
      <span class="evidence-pill">{{ toolStepCount }} tools</span>
      <span v-if="grounded" class="evidence-pill grounded"> 项目证据 {{ evidenceCount }} 项 </span>
      <span v-else-if="isTemplateFallback || dataMissingReason" class="evidence-pill missing">
        项目证据不足
      </span>
      <span v-if="isTemplateFallback" class="evidence-pill fallback">
        fallback: {{ fallbackReason || 'template' }}
      </span>
    </div>
    <el-collapse class="react-collapse">
      <el-collapse-item name="react-steps">
        <template #title>
          <div class="collapse-header">
            <span class="gear-icon spinning">⚙️</span>
            <span>展开智能体 ReAct 推理逻辑链 (共 {{ steps.length }} 步)</span>
          </div>
        </template>
        <div class="step-timeline">
          <div v-for="step in steps" :key="step.stepNumber" class="step-card">
            <div class="step-card-header font-bold text-glow">
              第 {{ step.stepNumber }} 步推理 (耗时: {{ step.durationMs }}ms)
            </div>
            <div class="step-field">
              <span class="label">🧠 思考 (Thought):</span>
              <p class="content-text thought-text">{{ step.thought }}</p>
            </div>
            <div class="step-field" v-if="step.action">
              <span class="label">🛠️ 调用工具 (Action):</span>
              <code class="code-box">{{ step.action }}({{ step.actionInput }})</code>
            </div>
            <div class="step-field" v-if="step.observation">
              <span class="label">🔍 观测结果 (Observation):</span>
              <el-scrollbar max-height="120px" class="observation-scroll">
                <pre
                  class="observation-pre font-mono"
                ><code>{{ formatJsonString(step.observation) }}</code></pre>
              </el-scrollbar>
            </div>
          </div>
        </div>
      </el-collapse-item>
    </el-collapse>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  steps: {
    type: Array,
    default: () => []
  },
  isTemplateFallback: {
    type: Boolean,
    default: false
  },
  fallbackReason: {
    type: String,
    default: ''
  },
  grounded: {
    type: Boolean,
    default: false
  },
  evidenceCount: {
    type: Number,
    default: 0
  },
  dataMissingReason: {
    type: String,
    default: ''
  }
})

const toolStepCount = computed(
  () => props.steps.filter((step) => step.action && step.action !== 'final_answer').length
)

const formatJsonString = (value) => {
  try {
    const obj = typeof value === 'string' ? JSON.parse(value) : value
    return JSON.stringify(obj, null, 2)
  } catch {
    return value
  }
}
</script>

<style scoped lang="scss">
.react-accordion-container {
  margin-bottom: 8px;

  .agent-evidence-strip {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-bottom: 8px;
  }

  .evidence-pill {
    font-size: 11px;
    line-height: 1;
    color: #cbd5e1;
    padding: 6px 8px;
    border-radius: 999px;
    background: rgba(148, 163, 184, 0.12);
    border: 1px solid rgba(148, 163, 184, 0.18);

    &.fallback {
      color: #fbbf24;
      background: rgba(251, 191, 36, 0.1);
      border-color: rgba(251, 191, 36, 0.22);
    }

    &.grounded {
      color: #34d399;
      background: rgba(52, 211, 153, 0.1);
      border-color: rgba(52, 211, 153, 0.22);
    }

    &.missing {
      color: #fb7185;
      background: rgba(251, 113, 133, 0.1);
      border-color: rgba(251, 113, 133, 0.22);
    }
  }

  .react-collapse {
    border: none !important;
    background: transparent !important;

    :deep(.el-collapse-item__header) {
      background: rgba(15, 23, 42, 0.4) !important;
      border: 1px solid rgba(255, 255, 255, 0.05) !important;
      border-radius: 8px;
      height: 32px;
      padding: 0 12px;
      color: #a78bfa;
      font-size: 11px;
    }

    :deep(.el-collapse-item__wrap) {
      background: transparent !important;
      border: none !important;
    }

    :deep(.el-collapse-item__content) {
      padding: 8px 0 0 0 !important;
    }
  }

  .collapse-header {
    display: flex;
    align-items: center;
    gap: 6px;

    .spinning {
      animation: spin 3s infinite linear;
    }

    .gear-icon {
      font-size: 12px;
    }
  }

  .step-timeline {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding-left: 8px;
    border-left: 1px dashed rgba(167, 139, 250, 0.2);
  }

  .step-card {
    background: rgba(15, 23, 42, 0.55);
    border: 1px solid rgba(255, 255, 255, 0.04);
    border-radius: 8px;
    padding: 10px;
    animation: stepReveal 0.32s ease both;

    &:nth-child(1) {
      animation-delay: 0.02s;
    }
    &:nth-child(2) {
      animation-delay: 0.1s;
    }
    &:nth-child(3) {
      animation-delay: 0.18s;
    }
    &:nth-child(4) {
      animation-delay: 0.26s;
    }
    &:nth-child(5) {
      animation-delay: 0.34s;
    }
    &:nth-child(n + 6) {
      animation-delay: 0.42s;
    }

    .step-card-header {
      font-size: 11px;
      color: #c084fc;
      margin-bottom: 6px;
    }

    .step-field {
      margin-bottom: 6px;

      &:last-child {
        margin-bottom: 0;
      }

      .label {
        font-size: 10px;
        color: #64748b;
        display: block;
        margin-bottom: 2px;
      }

      .content-text {
        font-size: 11px;
        margin: 0;
        line-height: 1.4;
      }

      .thought-text {
        color: #94a3b8;
      }

      .code-box {
        font-family: monospace;
        color: #f472b6;
        background: rgba(15, 23, 42, 0.4);
        padding: 1px 4px;
        border-radius: 4px;
        font-size: 10px;
      }

      .observation-scroll {
        background: rgba(15, 23, 42, 0.8);
        border: 1px solid rgba(255, 255, 255, 0.03);
        border-radius: 4px;
        padding: 6px;

        .observation-pre {
          margin: 0;
          font-size: 9px;
          color: #10b981;
          line-height: 1.3;
        }
      }
    }
  }
}

@keyframes spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

@keyframes stepReveal {
  from {
    opacity: 0;
    transform: translateY(6px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
</style>
