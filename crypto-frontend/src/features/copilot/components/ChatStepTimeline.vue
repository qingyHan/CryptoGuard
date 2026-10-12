<template>
  <div v-if="steps.length > 0" class="investigation-accordion-container">
    <div class="agent-evidence-strip">
      <span class="evidence-pill">{{ steps.length }} 条记录</span>
      <span class="evidence-pill">{{ toolStepCount }} 次工具调用</span>
      <span v-if="grounded" class="evidence-pill grounded">
        项目证据 {{ evidenceCount == null ? '数量未知' : `${evidenceCount} 项` }}
      </span>
      <span v-else-if="grounded === false" class="evidence-pill missing"> 项目证据不足 </span>
      <span v-else class="evidence-pill">证据资格未知</span>
      <span v-if="isTemplateFallback" class="evidence-pill fallback">
        降级：{{ fallbackReason || '原因未提供' }}
      </span>
    </div>
    <el-collapse class="investigation-collapse">
      <el-collapse-item name="investigation-steps">
        <template #title>
          <div class="collapse-header">
            <span>执行记录（{{ steps.length }} 条）</span>
          </div>
        </template>
        <div class="step-timeline">
          <div v-for="step in steps" :key="step.stepNumber" class="step-card">
            <div class="step-card-header font-bold">
              步骤 {{ step.stepNumber }} · 耗时 {{ step.durationMs }}ms
            </div>
            <div v-if="step.thought" class="step-field">
              <span class="label">步骤说明：</span>
              <p class="content-text thought-text">{{ step.thought }}</p>
            </div>
            <div class="step-field" v-if="step.action">
              <span class="label">{{
                step.action === 'final_answer' ? '输出动作：' : '工具调用：'
              }}</span>
              <code class="code-box">{{ step.action }}({{ step.actionInput }})</code>
            </div>
            <div class="step-field" v-if="step.observation">
              <span class="label">返回记录：</span>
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
    default: null
  },
  evidenceCount: {
    type: Number,
    default: null
  },
  dataMissingReason: {
    type: String,
    default: ''
  }
})

const toolStepCount = computed(
  () =>
    (Array.isArray(props.steps) ? props.steps : []).filter(
      (step) => step.action && step.action !== 'final_answer'
    ).length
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
.investigation-accordion-container {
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
    color: var(--color-text-secondary);
    padding: 6px 8px;
    border-radius: var(--radius-full);
    background: var(--color-bg-hover);
    border: 1px solid var(--color-border-base);

    &.fallback {
      color: var(--color-warning);
      background: var(--color-warning-bg);
      border-color: color-mix(in srgb, var(--color-warning) 32%, var(--color-border-base));
    }

    &.grounded {
      color: var(--color-success);
      background: var(--color-success-bg);
      border-color: color-mix(in srgb, var(--color-success) 32%, var(--color-border-base));
    }

    &.missing {
      color: var(--color-danger);
      background: var(--color-danger-bg);
      border-color: color-mix(in srgb, var(--color-danger) 32%, var(--color-border-base));
    }
  }

  .investigation-collapse.el-collapse {
    border: none;
    background: transparent;

    :deep(.el-collapse-item__header) {
      background: var(--color-bg-card);
      border: 1px solid var(--color-border-light);
      border-radius: var(--radius-lg);
      height: 32px;
      padding: 0 12px;
      color: var(--color-cognition);
      font-size: 11px;
    }

    :deep(.el-collapse-item__wrap) {
      background: transparent;
      border: none;
    }

    :deep(.el-collapse-item__content) {
      padding: 8px 0 0;
    }
  }

  .collapse-header {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .step-timeline {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding-left: 8px;
    border-left: 1px dashed var(--color-cognition-border);
  }

  .step-card {
    background: var(--color-bg-card);
    border: 1px solid var(--color-border-light);
    border-radius: var(--radius-lg);
    padding: 10px;
    animation: stepReveal var(--duration-slow) var(--ease-out) both;

    &:nth-child(1) {
      animation-delay: var(--duration-stagger-offset);
    }
    &:nth-child(2) {
      animation-delay: calc(var(--duration-stagger-offset) + var(--duration-stagger-step));
    }
    &:nth-child(3) {
      animation-delay: calc(
        var(--duration-stagger-offset) + var(--duration-stagger-step) + var(--duration-stagger-step)
      );
    }
    &:nth-child(4) {
      animation-delay: calc(
        var(--duration-stagger-offset) + var(--duration-stagger-step) +
          var(--duration-stagger-step) + var(--duration-stagger-step)
      );
    }
    &:nth-child(5) {
      animation-delay: calc(
        var(--duration-stagger-offset) + var(--duration-stagger-step) +
          var(--duration-stagger-step) + var(--duration-stagger-step) + var(--duration-stagger-step)
      );
    }
    &:nth-child(n + 6) {
      animation-delay: calc(
        var(--duration-stagger-offset) + var(--duration-stagger-step) +
          var(--duration-stagger-step) + var(--duration-stagger-step) +
          var(--duration-stagger-step) + var(--duration-stagger-step)
      );
    }

    .step-card-header {
      font-size: 11px;
      color: var(--color-cognition);
      margin-bottom: 6px;
    }

    .step-field {
      margin-bottom: 6px;

      &:last-child {
        margin-bottom: 0;
      }

      .label {
        font-size: 10px;
        color: var(--color-text-secondary);
        display: block;
        margin-bottom: 2px;
      }

      .content-text {
        font-size: 11px;
        margin: 0;
        line-height: 1.4;
      }

      .thought-text {
        color: var(--color-text-tertiary);
      }

      .code-box {
        font-family: var(--font-code);
        color: var(--color-cognition);
        background: var(--color-bg-hover);
        padding: 1px 4px;
        border-radius: 4px;
        font-size: 10px;
      }

      .observation-scroll {
        background: var(--color-bg-hover);
        border: 1px solid var(--color-border-light);
        border-radius: 4px;
        padding: 6px;

        .observation-pre {
          margin: 0;
          font-size: 9px;
          color: var(--color-text-secondary);
          line-height: 1.3;
        }
      }
    }
  }
}

@keyframes stepReveal {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}
</style>
