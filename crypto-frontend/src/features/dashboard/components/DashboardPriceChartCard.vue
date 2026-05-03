<template>
  <el-row :gutter="20">
    <el-col :span="24">
      <el-card>
        <template #header>
          <div class="card-header">
            <span>
              <span class="live-indicator" />
              实时价格走势
            </span>
            <div class="controls">
              <SymbolSelector
                :model-value="modelValue"
                size="small"
                width="150px"
                style="margin-right: 10px"
                @update:model-value="$emit('update:modelValue', $event)"
                @change="$emit('reload')"
                @symbols-loaded="$emit('symbols-loaded', $event)"
              />
              <el-button-group size="small">
                <el-button
                  v-for="item in intervals"
                  :key="item.value"
                  :type="priceInterval === item.value ? 'primary' : 'default'"
                  @click="$emit('interval-change', item.value)"
                >
                  {{ item.label }}
                </el-button>
              </el-button-group>
            </div>
          </div>
        </template>
        <v-chart
          :option="chartOption"
          style="height: 400px"
          autoresize
        />
      </el-card>
    </el-col>
  </el-row>
</template>

<script setup>
import SymbolSelector from '@/components/SymbolSelector.vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import {
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent
} from 'echarts/components'

use([
  CanvasRenderer,
  LineChart,
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent
])

defineEmits(['update:modelValue', 'reload', 'symbols-loaded', 'interval-change'])

defineProps({
  modelValue: {
    type: String,
    required: true
  },
  priceInterval: {
    type: String,
    required: true
  },
  chartOption: {
    type: Object,
    required: true
  }
})

const intervals = [
  { value: '1m', label: '1分钟' },
  { value: '5m', label: '5分钟' },
  { value: '1h', label: '1小时' },
  { value: '1d', label: '1天' }
]
</script>

<style scoped lang="scss">
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;

  .live-indicator {
    display: inline-block;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: #52c41a;
    margin-right: 8px;
    animation: blink 2s infinite;
  }
}

@keyframes blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.5; }
}
</style>
