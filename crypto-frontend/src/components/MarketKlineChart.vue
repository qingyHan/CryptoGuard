<template>
  <el-card class="kline-card">
    <template #header>
      <div class="card-header">
        <span>K线图 - {{ symbol }}</span>
        <div class="controls">
          <el-select
            :model-value="symbol"
            size="small"
            style="width: 150px; margin-right: 10px"
            @update:model-value="emit('update:symbol', $event)"
          >
            <el-option
              v-for="s in symbolOptions"
              :key="s"
              :label="s"
              :value="s"
            />
          </el-select>
          <el-select
            :model-value="interval"
            size="small"
            style="width: 120px"
            @update:model-value="emit('update:interval', $event)"
          >
            <el-option label="1分钟"  value="1m" />
            <el-option label="5分钟"  value="5m" />
            <el-option label="15分钟" value="15m" />
            <el-option label="1小时"  value="1h" />
            <el-option label="1天"    value="1d" />
          </el-select>
        </div>
      </div>
    </template>
    <VChart
      v-loading="loading"
      :option="chartOption"
      style="height: 500px"
      autoresize
    />
  </el-card>
</template>

<script setup>
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { CandlestickChart, BarChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent
} from 'echarts/components'

use([
  CanvasRenderer,
  CandlestickChart,
  BarChart,
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent
])

defineProps({
  symbol:        { type: String,  default: '' },
  interval:      { type: String,  default: '1m' },
  symbolOptions: { type: Array,   default: () => [] },
  loading:       { type: Boolean, default: false },
  chartOption:   { type: Object,  default: () => ({}) }
})

const emit = defineEmits(['update:symbol', 'update:interval'])
</script>

<style scoped>
.kline-card { margin-top: 20px; }

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.controls {
  display: flex;
  align-items: center;
}
</style>
