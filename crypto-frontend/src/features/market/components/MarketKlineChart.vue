<template>
  <el-card class="kline-card">
    <template #header>
      <div class="card-header">
        <div class="header-left">
          <span class="kline-title">K线图 - {{ symbol }}</span>
          <el-tag v-if="signalSummary" :type="signalSummary.type" size="small" effect="plain">
            {{ signalSummary.label }}
          </el-tag>
        </div>
        <div class="controls">
          <!-- 信号叠加切换：BUY/SELL 箭头、支撑压力位、异常 -->
          <el-tooltip
            :content="
              hasSignals
                ? '显示或隐藏模型 BUY/SELL 信号箭头'
                : '当前时间窗口暂无可绘制的 BUY/SELL 信号，仍可切换显示状态'
            "
            placement="top"
          >
            <el-checkbox
              v-model="showSignalsModel"
              :disabled="historical"
              size="small"
              class="overlay-toggle"
              :class="{ 'is-empty': !hasSignals }"
              @change="onToggleSignals"
            >
              信号 ({{ signalCount }})
            </el-checkbox>
          </el-tooltip>
          <el-tooltip content="显示支撑位与压力位水平线" placement="top">
            <el-checkbox
              v-model="showLevelsModel"
              size="small"
              class="overlay-toggle"
              :disabled="historical || !hasLevels"
              @change="onToggleLevels"
            >
              支撑/压力
            </el-checkbox>
          </el-tooltip>
          <el-select
            :model-value="symbol"
            aria-label="K 线交易对"
            size="small"
            style="width: 140px"
            @update:model-value="emit('update:symbol', $event)"
          >
            <el-option v-for="s in symbolOptions" :key="s" :label="s" :value="s" />
          </el-select>
          <el-select
            :model-value="interval"
            aria-label="K 线周期"
            size="small"
            style="width: 110px"
            @update:model-value="emit('update:interval', $event)"
          >
            <el-option label="1分钟" value="1m" />
            <el-option label="5分钟" value="5m" />
            <el-option label="15分钟" value="15m" />
            <el-option label="1小时" value="1h" />
            <el-option label="1天" value="1d" />
          </el-select>
        </div>
      </div>
    </template>
    <div v-if="focusStatus" role="status">
      {{ focusStatus }}
      <el-button size="small" :loading="loading" @click="emit('refresh')"
        >重试 / 刷新 K 线</el-button
      >
      <el-button v-if="historical" size="small" @click="emit('return-latest')"
        >返回最新行情</el-button
      >
    </div>
    <VChart v-loading="loading" :option="chartOption" style="height: 500px" autoresize />
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { CandlestickChart, BarChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent,
  MarkPointComponent,
  MarkLineComponent
} from 'echarts/components'

use([
  CanvasRenderer,
  CandlestickChart,
  BarChart,
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent,
  MarkPointComponent,
  MarkLineComponent
])

const props = defineProps({
  historical: { type: Boolean, default: false },
  focusStatus: { type: String, default: '' },
  symbol: { type: String, default: '' },
  interval: { type: String, default: '1m' },
  symbolOptions: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  chartOption: { type: Object, default: () => ({}) },
  /** 切换信号叠加（与 sessionStorage 双向绑定） */
  showSignals: { type: Boolean, default: true },
  /** 切换支撑/压力线叠加 */
  showLevels: { type: Boolean, default: true },
  /** 当前可用的信号数量（用于标签显示） */
  signalCount: { type: Number, default: 0 },
  /** 是否有可用支撑/压力数据（控制按钮可用状态） */
  hasLevels: { type: Boolean, default: false }
})

const emit = defineEmits([
  'refresh',
  'return-latest',
  'update:symbol',
  'update:interval',
  'update:showSignals',
  'update:showLevels'
])

const hasSignals = computed(() => props.signalCount > 0)

const showSignalsModel = computed({
  get: () => props.showSignals,
  set: (value) => emit('update:showSignals', value)
})

const showLevelsModel = computed({
  get: () => props.showLevels,
  set: (value) => emit('update:showLevels', value)
})

const onToggleSignals = (value) => emit('update:showSignals', value)
const onToggleLevels = (value) => emit('update:showLevels', value)

/**
 * 当显示信号时，给出"最近信号"摘要标签。
 * 摘要来自 chartOption.series[0].markPoint.data 最后一条。
 */
const signalSummary = computed(() => {
  if (!props.showSignals || !hasSignals.value) return null
  const series = props.chartOption?.series
  const candles = Array.isArray(series) ? series.find((s) => s?.name === 'K线') : null
  const points = candles?.markPoint?.data
  if (!Array.isArray(points) || points.length === 0) return null
  const last = points[points.length - 1]
  const signal = String(last?.value || last?.name || '').toUpperCase()
  if (signal === 'BUY') return { type: 'success', label: `最近信号：BUY` }
  if (signal === 'SELL') return { type: 'danger', label: `最近信号：SELL` }
  return null
})
</script>

<style scoped>
.kline-card {
  margin-top: 20px;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.kline-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.controls {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.overlay-toggle {
  margin-right: 0;
}

.overlay-toggle.is-empty {
  opacity: 0.72;
}
</style>
