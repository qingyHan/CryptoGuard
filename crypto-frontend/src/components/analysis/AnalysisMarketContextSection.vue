<template>
  <section class="analysis-market-context">
    <el-row
      :gutter="16"
      class="market-context-row"
    >
      <el-col
        :xs="24"
        :lg="12"
      >
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">支撑位与压力位</span>
            </div>
          </template>
          <div class="levels-container">
            <div class="levels-section resistance">
              <div class="levels-title">压力位 (阻力)</div>
              <div
                v-for="(level, idx) in levels.resistance"
                :key="'r' + idx"
                class="level-item"
              >
                <span class="level-price">${{ formatPrice(resolveLevelPrice(level)) }}</span>
                <el-progress
                  :percentage="resolveLevelStrength(level)"
                  :stroke-width="6"
                  color="#ef4444"
                  :show-text="false"
                  class="level-progress"
                />
                <span class="level-strength">{{ resolveLevelLabel(level) }}</span>
              </div>
              <div
                v-if="!levels.resistance?.length"
                class="no-data"
              >
                暂无数据
              </div>
            </div>

            <div class="current-price">
              当前价格: <strong>${{ formatPrice(currentPrice) }}</strong>
            </div>

            <div class="levels-section support">
              <div class="levels-title">支撑位</div>
              <div
                v-for="(level, idx) in levels.support"
                :key="'s' + idx"
                class="level-item"
              >
                <span class="level-price">${{ formatPrice(resolveLevelPrice(level)) }}</span>
                <el-progress
                  :percentage="resolveLevelStrength(level)"
                  :stroke-width="6"
                  color="#10b981"
                  :show-text="false"
                  class="level-progress"
                />
                <span class="level-strength">{{ resolveLevelLabel(level) }}</span>
              </div>
              <div
                v-if="!levels.support?.length"
                class="no-data"
              >
                暂无数据
              </div>
            </div>
          </div>
        </el-card>
      </el-col>

      <el-col
        :xs="24"
        :lg="12"
      >
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">币种相关性矩阵</span>
              <el-tooltip content="基于价格变动计算的皮尔逊相关系数">
                <el-icon><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="correlation-matrix">
            <table class="correlation-table">
              <thead>
                <tr>
                  <th />
                  <th
                    v-for="symbol in symbols"
                    :key="symbol"
                  >
                    {{ shortSymbol(symbol) }}
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="(row, i) in correlationMatrix"
                  :key="i"
                >
                  <td class="row-header">
                    {{ shortSymbol(symbols[i]) }}
                  </td>
                  <td
                    v-for="(val, j) in row"
                    :key="j"
                    :class="getCorrelationClass(val)"
                    :style="{ backgroundColor: getCorrelationColor(val) }"
                  >
                    {{ formatCorrelation(val) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="correlation-legend">
            <span><span class="dot high" /> 高相关 (&gt;0.8)</span>
            <span><span class="dot medium" /> 中相关 (0.5-0.8)</span>
            <span><span class="dot low" /> 低相关 (&lt;0.5)</span>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-row
      :gutter="16"
      class="market-context-row"
    >
      <el-col
        :xs="24"
        :lg="24"
      >
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">异常检测 (EWMA/CUSUM)</span>
              <div class="header-right">
                <el-tag
                  size="small"
                  type="info"
                >
                  方法: {{ anomalyData.method || 'EWMA/CUSUM' }}
                </el-tag>
                <el-tag
                  size="small"
                  type="warning"
                >
                  窗口: {{ anomalyData.windowMinutes || 0 }} 分钟
                </el-tag>
                <el-tag
                  v-if="anomalyData.totalAnomalies > 0"
                  size="small"
                  type="danger"
                >
                  异常: {{ anomalyData.totalAnomalies }}
                </el-tag>
              </div>
            </div>
          </template>

          <el-row :gutter="16">
            <el-col
              :xs="24"
              :sm="12"
            >
              <el-card
                shadow="never"
                class="inner-card"
              >
                <template #header>
                  <div class="card-header">
                    <span class="card-title">价格异常</span>
                  </div>
                </template>
                <el-table
                  :data="latestPriceAnomalies"
                  height="220"
                  stripe
                >
                  <el-table-column
                    prop="timestamp"
                    label="时间"
                    min-width="140"
                  >
                    <template #default="{ row }">
                      {{ formatTime(row.timestamp) }}
                    </template>
                  </el-table-column>
                  <el-table-column
                    prop="type"
                    label="类型"
                    width="120"
                  />
                  <el-table-column
                    prop="return"
                    label="变化"
                    width="120"
                  />
                  <el-table-column
                    prop="zScore"
                    label="Z分数"
                    width="100"
                  />
                </el-table>
              </el-card>
            </el-col>
            <el-col
              :xs="24"
              :sm="12"
            >
              <el-card
                shadow="never"
                class="inner-card"
              >
                <template #header>
                  <div class="card-header">
                    <span class="card-title">交易量异常</span>
                  </div>
                </template>
                <el-table
                  :data="latestVolumeAnomalies"
                  height="220"
                  stripe
                >
                  <el-table-column
                    prop="timestamp"
                    label="时间"
                    min-width="140"
                  >
                    <template #default="{ row }">
                      {{ formatTime(row.timestamp) }}
                    </template>
                  </el-table-column>
                  <el-table-column
                    prop="type"
                    label="类型"
                    width="140"
                  />
                  <el-table-column
                    prop="volume"
                    label="成交量"
                    min-width="120"
                  >
                    <template #default="{ row }">
                      {{ formatNumber(row.volume) }}
                    </template>
                  </el-table-column>
                  <el-table-column
                    prop="avgVolume"
                    label="均值"
                    min-width="100"
                  >
                    <template #default="{ row }">
                      {{ formatNumber(row.avgVolume) }}
                    </template>
                  </el-table-column>
                </el-table>
              </el-card>
            </el-col>
          </el-row>
        </el-card>
      </el-col>
    </el-row>

    <el-row
      :gutter="16"
      class="market-context-row"
    >
      <el-col :span="24">
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <div class="header-left">
                <span class="card-title">多币种价格走势对比</span>
                <el-tag
                  size="small"
                  type="info"
                >
                  以首点价格为基准100%
                </el-tag>
              </div>
              <div class="header-right">
                <el-checkbox-group
                  v-model="selectedSymbols"
                  size="small"
                >
                  <el-checkbox-button
                    v-for="symbol in symbols"
                    :key="symbol"
                    :value="symbol"
                  >
                    {{ shortSymbol(symbol) }}
                  </el-checkbox-button>
                </el-checkbox-group>
              </div>
            </div>
          </template>
          <div
            ref="priceChartRef"
            class="price-chart"
          />
        </el-card>
      </el-col>
    </el-row>
  </section>
</template>

<script setup>
import { computed, onMounted, watch } from 'vue'
import { QuestionFilled } from '@element-plus/icons-vue'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  LegendComponent
} from 'echarts/components'
import { formatDateTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { formatPrice, formatNumber } from '@/utils/formatters'
import { useECharts } from '@/composables/useECharts'

use([CanvasRenderer, LineChart, GridComponent, TooltipComponent, LegendComponent])

const props = defineProps({
  levels: {
    type: Object,
    default: () => ({ support: [], resistance: [] })
  },
  currentPrice: {
    type: Number,
    default: 0
  },
  symbols: {
    type: Array,
    default: () => []
  },
  correlationMatrix: {
    type: Array,
    default: () => []
  },
  anomalyData: {
    type: Object,
    default: () => ({
      method: '',
      windowMinutes: 0,
      totalAnomalies: 0,
      priceAnomalies: [],
      volumeAnomalies: []
    })
  },
  priceCompareData: {
    type: Object,
    default: () => ({})
  },
  modelValue: {
    type: Array,
    default: () => []
  }
})

const emit = defineEmits(['update:modelValue'])

const selectedSymbols = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value)
})

const latestPriceAnomalies = computed(() => [...(props.anomalyData.priceAnomalies || [])].slice(-5).reverse())
const latestVolumeAnomalies = computed(() => [...(props.anomalyData.volumeAnomalies || [])].slice(-5).reverse())

const { chartRef: priceChartRef, setOption: setPriceChartOption } = useECharts()

const shortSymbol = (symbol = '') => String(symbol).replace('-USDT', '')

const resolveLevelPrice = (level) => (typeof level === 'object' ? level.price : level)
const resolveLevelStrength = (level) => Number(typeof level === 'object' ? (level.strength || 70) : 70)
const resolveLevelLabel = (level) => (typeof level === 'object' ? (level.strength || '强') : '强')

const formatTime = (date) => formatDateTime(date, { showDate: true, showSeconds: true })

const getCorrelationClass = (val) => {
  if (val >= 0.8) return 'high-corr'
  if (val >= 0.5) return 'medium-corr'
  return 'low-corr'
}

const getCorrelationColor = (val) => {
  if (val === null || val === undefined) return '#f5f5f5'
  if (val >= 0.8) return 'rgba(59, 130, 246, 0.3)'
  if (val >= 0.5) return 'rgba(59, 130, 246, 0.15)'
  return 'rgba(59, 130, 246, 0.05)'
}

const formatCorrelation = (val) => {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return '-'
  return Number(val).toFixed(2)
}

const renderPriceChart = () => {
  if (!priceChartRef.value) return

  const colors = ['#3b82f6', '#10b981', '#f59e0b', '#ef4444']
  const series = []
  let xAxisData = []

  selectedSymbols.value.forEach((symbol, idx) => {
    const klines = props.priceCompareData[symbol] || []
    if (klines.length === 0) return

    const basePrice = Number(klines[0]?.close ?? klines[0]?.closePrice ?? 1) || 1
    const data = klines.map((k) => {
      const price = Number(k.close ?? k.closePrice ?? 0)
      return ((price / basePrice - 1) * 100).toFixed(2)
    })

    if (xAxisData.length === 0) {
      xAxisData = klines.map((k) => formatTimeOnly(parseDateTime(k.openTime || k.time), {
        showSeconds: false,
        fallback: '--:--'
      }))
    }

    series.push({
      name: shortSymbol(symbol),
      type: 'line',
      smooth: true,
      data,
      itemStyle: { color: colors[idx % colors.length] },
      lineStyle: { width: 2 }
    })
  })

  setPriceChartOption({
    tooltip: {
      trigger: 'axis',
      formatter: (params) => {
        let result = `${params[0]?.axisValue || ''}<br/>`
        params.forEach((p) => {
          result += `${p.marker} ${p.seriesName}: ${p.value}%<br/>`
        })
        return result
      }
    },
    legend: {
      data: selectedSymbols.value.map(shortSymbol),
      top: 5
    },
    grid: { left: '3%', right: '4%', bottom: '3%', containLabel: true },
    xAxis: { type: 'category', boundaryGap: false, data: xAxisData },
    yAxis: {
      type: 'value',
      name: '涨跌幅',
      axisLabel: { formatter: '{value}%' }
    },
    series
  })
}

watch(
  () => [selectedSymbols.value, props.priceCompareData],
  renderPriceChart,
  { deep: true }
)

onMounted(renderPriceChart)
</script>

<style scoped>
.market-context-row {
  margin-top: 16px;
}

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

.header-left,
.header-right {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.header-right {
  justify-content: flex-end;
}

.levels-container {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.levels-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.levels-title {
  font-size: 13px;
  font-weight: 600;
  color: #64748b;
  margin-bottom: 4px;
}

.level-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 12px;
  background: #f8fafc;
  border-radius: 6px;
}

.level-price {
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
  min-width: 100px;
}

.level-progress {
  width: 100px;
}

.level-strength {
  font-size: 12px;
  color: #64748b;
}

.current-price {
  text-align: center;
  padding: 12px;
  background: #3b82f6;
  color: white;
  border-radius: 6px;
  font-size: 14px;
}

.current-price strong {
  font-size: 18px;
}

.no-data {
  text-align: center;
  color: #94a3b8;
  padding: 12px;
}

.correlation-matrix {
  overflow-x: auto;
}

.correlation-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.correlation-table th,
.correlation-table td {
  padding: 10px;
  text-align: center;
  border: 1px solid #e2e8f0;
}

.correlation-table th,
.correlation-table .row-header {
  background: #f8fafc;
  font-weight: 600;
  color: #334155;
}

.correlation-legend {
  display: flex;
  justify-content: center;
  gap: 20px;
  margin-top: 12px;
  font-size: 12px;
  color: #64748b;
}

.correlation-legend .dot {
  display: inline-block;
  width: 12px;
  height: 12px;
  border-radius: 2px;
  margin-right: 4px;
}

.correlation-legend .dot.high {
  background: rgba(59, 130, 246, 0.3);
}

.correlation-legend .dot.medium {
  background: rgba(59, 130, 246, 0.15);
}

.correlation-legend .dot.low {
  background: rgba(59, 130, 246, 0.05);
}

.price-chart {
  height: 400px;
}
</style>
