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
          <path
            :d="`M0 10 L30 10 M25 5 L30 10 L25 15`"
            :stroke="stage.arrowColor || '#1890ff'"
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
    arrowColor: '#1890ff'
  },
  {
    name: 'Kafka',
    iconClass: 'kafka',
    icon: FolderOpened,
    value: props.kafkaBuffered,
    arrowColor: '#52c41a'
  },
  {
    name: 'Flink',
    iconClass: 'flink',
    icon: DataLine,
    value: props.flinkProcessed,
    arrowColor: '#722ed1'
  },
  {
    name: 'ClickHouse',
    iconClass: 'clickhouse',
    icon: DocumentCopy,
    value: props.clickhouseStored,
    arrowColor: '#faad14'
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
  background: #fff;
  border-radius: 8px;
  margin-bottom: 16px;
  flex-wrap: wrap;
  gap: 4px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.05);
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

.stage-icon.collector {
  background: rgba(24, 144, 255, 0.1);
  color: #1890ff;
}
.stage-icon.kafka {
  background: rgba(82, 196, 26, 0.1);
  color: #52c41a;
}
.stage-icon.flink {
  background: rgba(114, 46, 209, 0.1);
  color: #722ed1;
}
.stage-icon.clickhouse {
  background: rgba(250, 173, 20, 0.1);
  color: #faad14;
}
.stage-icon.alert {
  background: rgba(245, 34, 45, 0.1);
  color: #f5222d;
}

.stage-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.stage-text .name {
  font-size: 12px;
  color: #64748b;
  font-weight: 500;
  white-space: nowrap;
}

.stage-text .value {
  font-size: 16px;
  font-weight: 700;
  color: #1e293b;
}

.stage-text .value.alert-num {
  color: #f5222d;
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
