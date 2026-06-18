<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">🧠 模型信号与漂移监控</span>
        <div class="header-right">
          <el-tag size="small" type="info">信号</el-tag>
          <el-tag size="small" type="warning">漂移</el-tag>
        </div>
      </div>
    </template>

    <!-- 信号时间线散点图 -->
    <div v-if="signalRows.length > 0" class="signal-timeline-section">
      <div class="timeline-header">
        <span class="timeline-title">📍 信号时间线</span>
        <div class="timeline-legend">
          <span class="legend-item"><span class="legend-dot buy"></span>BUY</span>
          <span class="legend-item"><span class="legend-dot sell"></span>SELL</span>
          <span class="legend-item"><span class="legend-dot hold"></span>HOLD</span>
        </div>
      </div>
      <div ref="timelineChartRef" class="timeline-chart" />
    </div>

    <el-row :gutter="16">
      <!-- 模型信号 -->
      <el-col :xs="24" :sm="12">
        <el-card shadow="never" class="inner-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">模型信号</span>
            </div>
          </template>
          <el-table :data="signalRows" height="260" stripe>
            <el-table-column prop="ts" label="时间" min-width="140">
              <template #default="{ row }">{{ formatTime(row.ts || row.timestamp) }}</template>
            </el-table-column>
            <el-table-column prop="model_name" label="模型" width="120">
              <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
            </el-table-column>
            <el-table-column prop="timeframe" label="周期" width="80">
              <template #default="{ row }">{{ row.timeframe || '1m' }}</template>
            </el-table-column>
            <el-table-column prop="signal" label="信号" width="90">
              <template #default="{ row }">
                <el-tag :type="getSignalTagType(row.signal)">{{ row.signal || '-' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="score" label="评分" width="100">
              <template #default="{ row }">{{ formatNumber(row.score) }}</template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!signals || signals.length === 0" description="暂无模型信号" />
        </el-card>
      </el-col>

      <!-- 漂移监控 -->
      <el-col :xs="24" :sm="12">
        <el-card shadow="never" class="inner-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">漂移监控</span>
              <div class="drift-stats" v-if="driftRows.length > 0">
                <span class="drift-stat normal">✓ {{ driftStatusCounts.NORMAL }}</span>
                <span class="drift-stat warning">⚠ {{ driftStatusCounts.WARNING }}</span>
                <span class="drift-stat alert">✕ {{ driftStatusCounts.ALERT }}</span>
              </div>
            </div>
          </template>

          <!-- 漂移趋势折线图 -->
          <div v-if="driftRows.length > 0" class="drift-trend-section">
            <div ref="driftChartRef" class="drift-trend-chart" />
          </div>

          <el-table :data="driftRows" height="200" stripe>
            <el-table-column prop="ts" label="时间" min-width="140">
              <template #default="{ row }">{{ formatTime(row.ts || row.timestamp) }}</template>
            </el-table-column>
            <el-table-column prop="model_name" label="模型" width="120">
              <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
            </el-table-column>
            <el-table-column prop="drift_score" label="漂移分" width="90">
              <template #default="{ row }">{{
                formatNumber(row.drift_score || row.driftScore)
              }}</template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="getDriftTagType(row.status)">{{ row.status || '-' }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!drifts || drifts.length === 0" description="暂无漂移数据" />
        </el-card>
      </el-col>
    </el-row>
  </el-card>
</template>

<script setup>
import { computed, watch, ref, onUnmounted } from 'vue'
import { formatDateTime } from '@/utils/datetime'
import { formatNumber } from '@/utils/formatters'
import * as echarts from 'echarts/core'
import { ScatterChart, LineChart } from 'echarts/charts'
import { CanvasRenderer } from 'echarts/renderers'
import { GridComponent, TooltipComponent, MarkLineComponent } from 'echarts/components'

echarts.use([
  CanvasRenderer,
  ScatterChart,
  LineChart,
  GridComponent,
  TooltipComponent,
  MarkLineComponent
])

const props = defineProps({
  signals: { type: Array, default: () => [] },
  drifts: { type: Array, default: () => [] }
})

const signalRows = computed(() => (props.signals || []).slice(0, 50))
const driftRows = computed(() => (props.drifts || []).slice(0, 24))

// 漂移状态统计
const driftStatusCounts = computed(() => {
  const counts = { NORMAL: 0, WARNING: 0, ALERT: 0 }
  driftRows.value.forEach((r) => {
    const status = r.status || 'NORMAL'
    if (counts[status] !== undefined) counts[status]++
    else counts.NORMAL++
  })
  return counts
})

const formatTime = (date) => formatDateTime(date, { showDate: true, showSeconds: true })

const getSignalTagType = (signal) => {
  if (signal === 'BUY') return 'success'
  if (signal === 'SELL') return 'danger'
  return 'info'
}

const getDriftTagType = (status) => {
  if (status === 'ALERT') return 'danger'
  if (status === 'WARNING') return 'warning'
  return 'success'
}

// ── Signal Timeline Chart ─────────────────────────────────────────
const timelineChartRef = ref(null)
let chartInstance = null

const SIGNAL_COLORS = {
  BUY: '#10b981',
  SELL: '#ef4444',
  HOLD: '#94a3b8'
}

const SIGNAL_SYMBOLS = {
  BUY: 'triangle',
  SELL: 'path://M0,0 L10,0 L5,10 Z', // downward triangle
  HOLD: 'circle'
}

const buildTimelineOption = (rows) => {
  if (!rows || rows.length === 0) return {}

  const buyData = []
  const sellData = []
  const holdData = []

  rows.forEach((r) => {
    const time = formatTime(r.ts || r.timestamp)
    const score = Number(r.score) || 0
    const model = r.model_name || r.modelName || 'unknown'
    const point = { value: [time, score], model, signal: r.signal }

    if (r.signal === 'BUY') buyData.push(point)
    else if (r.signal === 'SELL') sellData.push(point)
    else holdData.push(point)
  })

  const makeSeries = (name, data, color, symbol) => ({
    name,
    type: 'scatter',
    data,
    symbolSize: name === 'HOLD' ? 6 : 10,
    symbol,
    itemStyle: { color },
    emphasis: { scale: 1.6 }
  })

  return {
    tooltip: {
      trigger: 'item',
      backgroundColor: 'rgba(255,255,255,0.96)',
      borderColor: '#e2e8f0',
      textStyle: { color: '#1e293b', fontSize: 12 },
      formatter: (p) => {
        const d = p.data
        const color = SIGNAL_COLORS[d.signal] || '#94a3b8'
        return `<div style="font-weight:600;margin-bottom:4px">${d.value[0]}</div>
                <div>模型: <b>${d.model}</b></div>
                <div>信号: <span style="color:${color};font-weight:700">${d.signal}</span></div>
                <div>评分: <b>${Number(d.value[1]).toFixed(4)}</b></div>`
      }
    },
    grid: { left: '3%', right: '4%', top: 10, bottom: 30, containLabel: true },
    xAxis: {
      type: 'category',
      boundaryGap: true,
      axisLine: { lineStyle: { color: '#cbd5e1' } },
      axisLabel: { fontSize: 10, color: '#94a3b8', rotate: 30 },
      data: rows.map((r) => formatTime(r.ts || r.timestamp))
    },
    yAxis: {
      type: 'value',
      name: 'Score',
      nameTextStyle: { fontSize: 11, color: '#94a3b8' },
      min: 0,
      max: 1,
      splitLine: { lineStyle: { type: 'dashed', color: '#f1f5f9' } },
      axisLabel: { fontSize: 10, color: '#94a3b8' }
    },
    series: [
      makeSeries('BUY', buyData, SIGNAL_COLORS.BUY, SIGNAL_SYMBOLS.BUY),
      makeSeries('SELL', sellData, SIGNAL_COLORS.SELL, SIGNAL_SYMBOLS.SELL),
      makeSeries('HOLD', holdData, SIGNAL_COLORS.HOLD, SIGNAL_SYMBOLS.HOLD)
    ]
  }
}

const renderChart = () => {
  if (!timelineChartRef.value) return
  if (!chartInstance) {
    chartInstance = echarts.init(timelineChartRef.value)
  }
  const option = buildTimelineOption(signalRows.value)
  if (Object.keys(option).length > 0) {
    chartInstance.setOption(option, true)
  }
}

watch(
  signalRows,
  () => {
    // next tick to ensure DOM is ready
    setTimeout(renderChart, 100)
  },
  { immediate: true, deep: true }
)

// Handle resize
const onResize = () => {
  chartInstance?.resize()
  driftChartInstance?.resize()
}
if (typeof window !== 'undefined') {
  window.addEventListener('resize', onResize)
}

// ── Drift Trend Chart ─────────────────────────────────────────────
const driftChartRef = ref(null)
let driftChartInstance = null

const buildDriftTrendOption = (rows) => {
  if (!rows || rows.length === 0) return {}
  const sorted = [...rows].reverse()
  const times = sorted.map((r) => formatTime(r.ts || r.timestamp))
  const scores = sorted.map((r) => Number(r.drift_score || r.driftScore || 0))
  const colors = sorted.map((r) => {
    const s = r.status
    if (s === 'ALERT') return '#ef4444'
    if (s === 'WARNING') return '#f59e0b'
    return '#10b981'
  })

  return {
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(255,255,255,0.96)',
      borderColor: '#e2e8f0',
      textStyle: { color: '#1e293b', fontSize: 12 }
    },
    grid: { left: '3%', right: '4%', top: 10, bottom: 28, containLabel: true },
    xAxis: {
      type: 'category',
      data: times,
      axisLabel: { fontSize: 9, color: '#94a3b8', rotate: 30 },
      axisLine: { lineStyle: { color: '#e2e8f0' } }
    },
    yAxis: {
      type: 'value',
      name: 'Drift',
      nameTextStyle: { fontSize: 11, color: '#94a3b8' },
      splitLine: { lineStyle: { type: 'dashed', color: '#f1f5f9' } },
      axisLabel: { fontSize: 10, color: '#94a3b8' }
    },
    series: [
      {
        type: 'line',
        data: scores,
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: { color: '#6366f1', width: 2 },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(99, 102, 241, 0.25)' },
            { offset: 1, color: 'rgba(99, 102, 241, 0.02)' }
          ])
        },
        itemStyle: {
          color: (params) => colors[params.dataIndex] || '#10b981'
        },
        markLine: {
          silent: true,
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#f59e0b', width: 1 },
          data: [{ yAxis: 0.5, label: { formatter: 'WARNING', fontSize: 10, color: '#f59e0b' } }]
        }
      }
    ]
  }
}

const renderDriftChart = () => {
  if (!driftChartRef.value) return
  if (!driftChartInstance) {
    driftChartInstance = echarts.init(driftChartRef.value)
  }
  const option = buildDriftTrendOption(driftRows.value)
  if (Object.keys(option).length > 0) {
    driftChartInstance.setOption(option, true)
  }
}

watch(
  driftRows,
  () => {
    setTimeout(renderDriftChart, 120)
  },
  { immediate: true, deep: true }
)

onUnmounted(() => {
  if (typeof window !== 'undefined') {
    window.removeEventListener('resize', onResize)
  }
  chartInstance?.dispose()
  chartInstance = null
  driftChartInstance?.dispose()
  driftChartInstance = null
})
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: #1e293b;
}

.header-right {
  display: flex;
  gap: 6px;
}

.inner-card {
  background: #f8fafc;
  border: 1px solid #eef2f7;
}

/* Signal Timeline */
.signal-timeline-section {
  margin-bottom: 16px;
  padding: 12px 16px;
  background: linear-gradient(135deg, #f8fafc 0%, #eef2f7 100%);
  border-radius: 8px;
  border: 1px solid #e2e8f0;
}

.timeline-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}

.timeline-title {
  font-size: 14px;
  font-weight: 600;
  color: #475569;
}

.timeline-legend {
  display: flex;
  gap: 12px;
}

.legend-item {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: #64748b;
}

.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;
}

.legend-dot.buy {
  background: #10b981;
  clip-path: polygon(50% 0%, 0% 100%, 100% 100%);
}
.legend-dot.sell {
  background: #ef4444;
  clip-path: polygon(0% 0%, 100% 0%, 50% 100%);
}
.legend-dot.hold {
  background: #94a3b8;
  border-radius: 50%;
}

.timeline-chart {
  height: 200px;
  width: 100%;
}

/* 漂移趋势图 */
.drift-trend-section {
  margin-bottom: 12px;
}

.drift-trend-chart {
  height: 180px;
  width: 100%;
}

/* 漂移状态统计标签 */
.drift-stats {
  display: flex;
  gap: 8px;
  align-items: center;
}

.drift-stat {
  font-size: 12px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 6px;
}

.drift-stat.normal {
  color: #10b981;
  background: rgba(16, 185, 129, 0.1);
}

.drift-stat.warning {
  color: #f59e0b;
  background: rgba(245, 158, 11, 0.1);
}

.drift-stat.alert {
  color: #ef4444;
  background: rgba(239, 68, 68, 0.1);
}
</style>
