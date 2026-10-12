<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">模型信号与漂移监控</span>
        <div class="header-right">
          <el-tag size="small" type="info">信号</el-tag>
          <el-tag size="small" type="warning">漂移</el-tag>
        </div>
      </div>
    </template>

    <!-- 信号时间线散点图 -->
    <div v-if="signalRows.length > 0" class="signal-timeline-section">
      <div class="timeline-header">
        <span class="timeline-title">信号时间线</span>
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
        <section class="inner-card">
          <div class="inner-card-header">
            <span class="section-title">模型信号</span>
          </div>
          <el-table
            :scrollbar-tabindex="0"
            v-if="signalRows.length > 0"
            :data="signalRows"
            height="260"
          >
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
            <el-table-column prop="score" label="评分" width="100" align="right">
              <template #default="{ row }">{{ formatNumber(row.score) }}</template>
            </el-table-column>
          </el-table>
          <el-empty
            v-if="!signals || signals.length === 0"
            description="当前交易对与时框尚未产生模型信号，请调整筛选或稍后刷新"
          />
        </section>
      </el-col>

      <!-- 漂移监控 -->
      <el-col :xs="24" :sm="12">
        <section class="inner-card">
          <div class="inner-card-header">
            <span class="section-title">漂移监控</span>
            <div class="drift-stats" v-if="driftRows.length > 0">
              <span class="drift-stat normal">正常 {{ driftStatusCounts.NORMAL }}</span>
              <span class="drift-stat warning">预警 {{ driftStatusCounts.WARNING }}</span>
              <span class="drift-stat alert">告警 {{ driftStatusCounts.ALERT }}</span>
            </div>
          </div>

          <!-- 漂移趋势折线图 -->
          <div v-if="driftRows.length > 0" class="drift-trend-section">
            <div ref="driftChartRef" class="drift-trend-chart" />
          </div>

          <el-table
            :scrollbar-tabindex="0"
            v-if="driftRows.length > 0"
            :data="driftRows"
            height="200"
          >
            <el-table-column prop="ts" label="时间" min-width="140">
              <template #default="{ row }">{{ formatTime(row.ts || row.timestamp) }}</template>
            </el-table-column>
            <el-table-column prop="model_name" label="模型" width="120">
              <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
            </el-table-column>
            <el-table-column prop="drift_score" label="漂移分" width="90" align="right">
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
          <el-empty
            v-if="!drifts || drifts.length === 0"
            description="尚未积累足够的漂移样本，请等待评估窗口形成后刷新"
          />
        </section>
      </el-col>
    </el-row>
  </el-card>
</template>

<script setup>
import { computed, watch, ref, onMounted, onUnmounted } from 'vue'
import { formatDateTime } from '@/utils/datetime'
import { formatNumber } from '@/utils/formatters'
import { useTheme } from '@/composables/useTheme'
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
const { chartThemeName } = useTheme()

const signalRows = computed(() => (Array.isArray(props.signals) ? props.signals : []).slice(0, 50))
const driftRows = computed(() => (Array.isArray(props.drifts) ? props.drifts : []).slice(0, 24))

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
let timelineRenderTimer = null
let driftRenderTimer = null
let themeRenderTimer = null

const readChartColors = () => {
  const styles = getComputedStyle(document.documentElement)
  const token = (name) => styles.getPropertyValue(`--${name}`).trim()
  return {
    BUY: token('color-up'),
    SELL: token('color-down'),
    HOLD: token('color-text-tertiary'),
    BRAND: token('color-brand-500'),
    WARNING: token('color-warning')
  }
}

const SIGNAL_SYMBOLS = {
  BUY: 'triangle',
  SELL: 'path://M0,0 L10,0 L5,10 Z', // downward triangle
  HOLD: 'circle'
}

const buildTimelineOption = (rows) => {
  if (!rows || rows.length === 0) return {}
  const colors = readChartColors()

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
      textStyle: { fontSize: 12 },
      formatter: (p) => {
        const d = p.data
        const color = colors[d.signal] || colors.HOLD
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
      axisLabel: { fontSize: 10, rotate: 30 },
      data: rows.map((r) => formatTime(r.ts || r.timestamp))
    },
    yAxis: {
      type: 'value',
      name: 'Score',
      nameTextStyle: { fontSize: 11 },
      min: 0,
      max: 1,
      splitLine: { lineStyle: { type: 'dashed' } },
      axisLabel: { fontSize: 10 }
    },
    series: [
      makeSeries('BUY', buyData, colors.BUY, SIGNAL_SYMBOLS.BUY),
      makeSeries('SELL', sellData, colors.SELL, SIGNAL_SYMBOLS.SELL),
      makeSeries('HOLD', holdData, colors.HOLD, SIGNAL_SYMBOLS.HOLD)
    ]
  }
}

const renderChart = () => {
  if (!timelineChartRef.value) return
  if (!chartInstance) {
    chartInstance = echarts.init(timelineChartRef.value, chartThemeName.value)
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
    if (timelineRenderTimer) clearTimeout(timelineRenderTimer)
    timelineRenderTimer = setTimeout(renderChart, 100)
  },
  { immediate: true, deep: true }
)

// Handle resize
const onResize = () => {
  chartInstance?.resize()
  driftChartInstance?.resize()
}
// ── Drift Trend Chart ─────────────────────────────────────────────
const driftChartRef = ref(null)
let driftChartInstance = null

const buildDriftTrendOption = (rows) => {
  if (!rows || rows.length === 0) return {}
  const themeColors = readChartColors()
  const sorted = [...rows].reverse()
  const times = sorted.map((r) => formatTime(r.ts || r.timestamp))
  const scores = sorted.map((r) => Number(r.drift_score || r.driftScore || 0))
  const colors = sorted.map((r) => {
    const s = r.status
    if (s === 'ALERT') return themeColors.SELL
    if (s === 'WARNING') return themeColors.WARNING
    return themeColors.BUY
  })

  return {
    tooltip: {
      trigger: 'axis',
      textStyle: { fontSize: 12 }
    },
    grid: { left: '3%', right: '4%', top: 10, bottom: 28, containLabel: true },
    xAxis: {
      type: 'category',
      data: times,
      axisLabel: { fontSize: 9, rotate: 30 }
    },
    yAxis: {
      type: 'value',
      name: 'Drift',
      nameTextStyle: { fontSize: 11 },
      splitLine: { lineStyle: { type: 'dashed' } },
      axisLabel: { fontSize: 10 }
    },
    series: [
      {
        type: 'line',
        data: scores,
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: { color: themeColors.BRAND, width: 2 },
        areaStyle: {
          color: themeColors.BRAND,
          opacity: 0.12
        },
        itemStyle: {
          color: (params) => colors[params.dataIndex] || themeColors.BUY
        },
        markLine: {
          silent: true,
          symbol: 'none',
          lineStyle: { type: 'dashed', color: themeColors.WARNING, width: 1 },
          data: [
            {
              yAxis: 0.5,
              label: { formatter: 'WARNING', fontSize: 10, color: themeColors.WARNING }
            }
          ]
        }
      }
    ]
  }
}

const renderDriftChart = () => {
  if (!driftChartRef.value) return
  if (!driftChartInstance) {
    driftChartInstance = echarts.init(driftChartRef.value, chartThemeName.value)
  }
  const option = buildDriftTrendOption(driftRows.value)
  if (Object.keys(option).length > 0) {
    driftChartInstance.setOption(option, true)
  }
}

watch(
  driftRows,
  () => {
    if (driftRenderTimer) clearTimeout(driftRenderTimer)
    driftRenderTimer = setTimeout(renderDriftChart, 120)
  },
  { immediate: true, deep: true }
)

watch(chartThemeName, () => {
  chartInstance?.dispose()
  chartInstance = null
  driftChartInstance?.dispose()
  driftChartInstance = null
  if (themeRenderTimer) clearTimeout(themeRenderTimer)
  themeRenderTimer = setTimeout(() => {
    renderChart()
    renderDriftChart()
  }, 0)
})

onMounted(() => {
  window.addEventListener('resize', onResize)
})

onUnmounted(() => {
  window.removeEventListener('resize', onResize)
  if (timelineRenderTimer) clearTimeout(timelineRenderTimer)
  if (driftRenderTimer) clearTimeout(driftRenderTimer)
  if (themeRenderTimer) clearTimeout(themeRenderTimer)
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
  color: var(--color-text-primary);
}

.header-right {
  display: flex;
  gap: 6px;
}

.inner-card {
  height: 100%;
  padding: var(--space-4);
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
}

.inner-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  margin-bottom: var(--space-3);
}

.section-title {
  color: var(--color-text-secondary);
  font-size: var(--text-sm);
  font-weight: var(--font-weight-semibold);
}

/* Signal Timeline */
.signal-timeline-section {
  margin-bottom: 16px;
  padding: 12px 16px;
  background: var(--color-bg-hover);
  border-radius: var(--radius-lg);
  border: 1px solid var(--color-border-base);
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
  color: var(--color-text-secondary);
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
  color: var(--color-text-secondary);
}

.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;
}

.legend-dot.buy {
  background: var(--color-up);
  clip-path: polygon(50% 0%, 0% 100%, 100% 100%);
}
.legend-dot.sell {
  background: var(--color-down);
  clip-path: polygon(0% 0%, 100% 0%, 50% 100%);
}
.legend-dot.hold {
  background: var(--color-text-tertiary);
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
  border-radius: var(--radius-md);
}

.drift-stat.normal {
  color: var(--color-success);
  background: var(--color-success-bg);
}

.drift-stat.warning {
  color: var(--color-warning);
  background: var(--color-warning-bg);
}

.drift-stat.alert {
  color: var(--color-danger);
  background: var(--color-danger-bg);
}
</style>
