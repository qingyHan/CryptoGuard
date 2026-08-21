<template>
  <div class="data-pipeline">
    <div v-for="(stage, idx) in stages" :key="stage.name" class="pipeline-row">
      <div class="pipeline-stage">
        <div class="stage-icon" :class="stage.iconClass">
          <el-icon><component :is="stage.icon" /></el-icon>
        </div>
        <div class="stage-text">
          <span class="name">{{ stage.name }}</span>
          <span class="value" :class="stage.valueClass">{{ formatNumber(stage.value) }}</span>
        </div>
      </div>
      <div v-if="idx < stages.length - 1" class="pipeline-arrow">
        <svg width="40" height="20">
          <!-- stroke 走 CSS 属性而非 SVG presentation attribute：后者不解析 var() -->
          <path
            :d="`M0 10 L30 10 M25 5 L30 10 L25 15`"
            :style="{ stroke: stage.arrowColor || 'var(--color-brand-500)' }"
            fill="none"
            stroke-width="2"
          />
        </svg>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import {
  Connection,
  FolderOpened,
  DataLine,
  DocumentCopy,
  BellFilled
} from '@element-plus/icons-vue'
import { formatInteger as formatNumber } from '@/utils/formatters'

const props = defineProps({
  okxReceived: { type: Number, default: 0 },
  kafkaBuffered: { type: Number, default: 0 },
  flinkProcessed: { type: Number, default: 0 },
  clickhouseStored: { type: Number, default: 0 },
  alertsGenerated: { type: Number, default: 0 }
})

const stages = computed(() => [
  {
    name: '数据采集',
    iconClass: 'collector',
    icon: Connection,
    value: props.okxReceived,
    arrowColor: 'var(--color-brand-500)'
  },
  {
    name: 'Kafka',
    iconClass: 'kafka',
    icon: FolderOpened,
    value: props.kafkaBuffered,
    arrowColor: 'var(--color-success)'
  },
  {
    name: 'Flink',
    iconClass: 'flink',
    icon: DataLine,
    value: props.flinkProcessed,
    arrowColor: 'var(--color-cognition)'
  },
  {
    name: 'ClickHouse',
    iconClass: 'clickhouse',
    icon: DocumentCopy,
    value: props.clickhouseStored,
    arrowColor: 'var(--color-warning)'
  },
  {
    name: '预警',
    iconClass: 'alert',
    icon: BellFilled,
    value: props.alertsGenerated,
    valueClass: 'alert-num'
  }
])
</script>

<style scoped>
.data-pipeline {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px 20px;
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  margin-bottom: 16px;
  flex-wrap: wrap;
  gap: 4px;
  box-shadow: var(--shadow-xs);
}

.pipeline-row {
  display: flex;
  align-items: center;
}

/* 关键改动：图标+文字横向排列（图标在左，文字在右） */
.pipeline-stage {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 10px;
}

.stage-icon {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  flex-shrink: 0;
}

/* 阶段图标配色映射到 token 语义序列：brand / success / violet(认知紫作二级分类色) / amber / danger */
.stage-icon.collector {
  background: color-mix(in srgb, var(--color-brand-500) 12%, transparent);
  color: var(--color-brand-500);
}
.stage-icon.kafka {
  background: var(--color-success-bg);
  color: var(--color-success);
}
.stage-icon.flink {
  background: var(--color-cognition-bg);
  color: var(--color-cognition);
}
.stage-icon.clickhouse {
  background: var(--color-warning-bg);
  color: var(--color-warning);
}
.stage-icon.alert {
  background: var(--color-danger-bg);
  color: var(--color-danger);
}

.stage-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.stage-text .name {
  font-size: 12px;
  color: var(--color-text-secondary);
  font-weight: 500;
  white-space: nowrap;
}

.stage-text .value {
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text-primary);
  font-variant-numeric: tabular-nums;
}

.stage-text .value.alert-num {
  color: var(--color-danger);
}

.pipeline-arrow {
  display: flex;
  align-items: center;
  margin: 0 6px;
}

@media (max-width: 768px) {
  .data-pipeline {
    flex-direction: column;
  }
  .pipeline-arrow {
    transform: rotate(90deg);
  }
}
</style>
