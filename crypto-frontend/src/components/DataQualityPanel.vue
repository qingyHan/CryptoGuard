<template>
  <div class="dq-panel">
    <div class="dq-header">
      <span class="title">数据质量（DQ）</span>
      <el-tag
        size="small"
        :type="stats.avgScore >= 0.9 ? 'success' : (stats.avgScore >= 0.75 ? 'warning' : 'danger')"
      >
        评分 {{ (stats.avgScore * 100).toFixed(1) }}%
      </el-tag>
    </div>

    <div class="dq-grid">
      <div class="dq-item">
        <div class="label">覆盖率</div>
        <div class="value">{{ (stats.coverage * 100).toFixed(1) }}%</div>
      </div>
      <div class="dq-item">
        <div class="label">源覆盖率</div>
        <div class="value" :class="sourceHealth.globalCoverage >= 0.67 ? '' : 'warning'">
          {{ (sourceHealth.globalCoverage * 100).toFixed(1) }}%
        </div>
      </div>
      <div class="dq-item">
        <div class="label">缺失率</div>
        <div class="value warning">{{ (stats.missingRate * 100).toFixed(2) }}%</div>
      </div>
      <div class="dq-item">
        <div class="label">异常率</div>
        <div class="value danger">{{ (stats.outlierRate * 100).toFixed(2) }}%</div>
      </div>
      <div class="dq-item">
        <div class="label">采集质量</div>
        <div class="value">{{ stats.avgScore.toFixed(3) }}</div>
      </div>
      <div class="dq-item">
        <div class="label">降级交易对</div>
        <div class="value" :class="sourceHealth.degradedSymbols > 0 ? 'danger' : ''">
          {{ sourceHealth.degradedSymbols }}/{{ sourceHealth.activeSymbols || 0 }}
        </div>
      </div>
    </div>

    <div class="dq-chart">
      <v-chart :option="dqTrendOption" style="height: 160px" autoresize />
    </div>

    <div class="dq-chart source-trend">
      <div class="trend-title">源覆盖率趋势</div>
      <v-chart :option="sourceTrendOption" style="height: 140px" autoresize />
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import { TooltipComponent, GridComponent } from 'echarts/components'
import { formatTimeOnly } from '@/utils/datetime'

use([CanvasRenderer, LineChart, TooltipComponent, GridComponent])

const props = defineProps({
  stats: {
    type: Object,
    default: () => ({ avgScore: 0, missingRate: 0, outlierRate: 0, coverage: 0 })
  },
  sourceHealth: {
    type: Object,
    default: () => ({ globalCoverage: 0, degradedSymbols: 0, activeSymbols: 0 })
  },
  dqTrend:     { type: Array, default: () => [] },
  sourceTrend: { type: Array, default: () => [] }
})

const formatDqTime = (ts) => formatTimeOnly(ts, { showSeconds: false, fallback: '' })

const dqTrendOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    formatter: (params) => {
      const point = params[0]
      return `${point.axisValue}<br/>DQ评分: ${(point.value * 100).toFixed(2)}%`
    }
  },
  xAxis: {
    type: 'category',
    data: props.dqTrend.map(item => formatDqTime(item.ts)),
    boundaryGap: false,
    axisLabel: { fontSize: 10 }
  },
  yAxis: {
    type: 'value', min: 0, max: 1,
    axisLabel: { formatter: (val) => `${Math.round(val * 100)}%` }
  },
  grid: { left: '4%', right: '4%', bottom: '6%', top: '10%', containLabel: true },
  series: [{
    name: 'DQ评分',
    type: 'line',
    data: props.dqTrend.map(item => Number(item.avg_score || item.avgScore || 0)),
    smooth: true,
    symbol: 'none',
    lineStyle: { width: 2, color: '#10b981' },
    areaStyle: {
      color: {
        type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [
          { offset: 0, color: 'rgba(16, 185, 129, 0.35)' },
          { offset: 1, color: 'rgba(16, 185, 129, 0.05)' }
        ]
      }
    }
  }]
}))

const sourceTrendOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    formatter: (params) => {
      const point = params[0]
      return `${point.axisValue}<br/>源覆盖率: ${(point.value * 100).toFixed(2)}%`
    }
  },
  xAxis: {
    type: 'category',
    data: props.sourceTrend.map(item => formatDqTime(item.ts)),
    boundaryGap: false,
    axisLabel: { fontSize: 10 }
  },
  yAxis: {
    type: 'value', min: 0, max: 1,
    axisLabel: { formatter: (val) => `${Math.round(val * 100)}%` }
  },
  grid: { left: '4%', right: '4%', bottom: '6%', top: '10%', containLabel: true },
  series: [{
    name: '源覆盖率',
    type: 'line',
    data: props.sourceTrend.map(item => Number(item.global_coverage || item.globalCoverage || 0)),
    smooth: true,
    symbol: 'none',
    lineStyle: { width: 2, color: '#2563eb' },
    areaStyle: {
      color: {
        type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [
          { offset: 0, color: 'rgba(37, 99, 235, 0.35)' },
          { offset: 1, color: 'rgba(37, 99, 235, 0.05)' }
        ]
      }
    }
  }]
}))
</script>

<style scoped>
.dq-panel {
  background: #fff;
  border-radius: 8px;
  padding: 16px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.05);
  margin-bottom: 16px;
}

.dq-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.dq-header .title {
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
}

.dq-grid {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 12px;
  margin-bottom: 12px;
}

@media (max-width: 1200px) {
  .dq-grid { grid-template-columns: repeat(3, 1fr); }
}

@media (max-width: 768px) {
  .dq-grid { grid-template-columns: repeat(2, 1fr); }
}

.dq-item {
  text-align: center;
  background: #f8fafc;
  padding: 10px;
  border-radius: 6px;
}

.dq-item .label {
  font-size: 11px;
  color: #64748b;
  margin-bottom: 4px;
}

.dq-item .value {
  font-size: 18px;
  font-weight: 700;
  color: #1e293b;
}

.dq-item .value.warning { color: #f59e0b; }
.dq-item .value.danger  { color: #ef4444; }

.dq-chart { margin-top: 8px; }

.trend-title {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 4px;
  padding-left: 4px;
}

.source-trend { margin-top: 4px; }
</style>
