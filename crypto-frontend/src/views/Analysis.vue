<template>
  <div class="analysis-view">
    <!-- 页面头部 -->
    <div class="page-header">
      <div class="header-left">
        <h2>数据分析中心</h2>
        <el-tag
          :type="systemStatus === 'healthy' ? 'success' : 'warning'"
          size="small"
        >
          {{ systemStatus === 'healthy' ? '数据正常' : '数据延迟' }}
        </el-tag>
      </div>
      <div class="header-right">
        <SymbolSelector
          v-model="selectedSymbol"
          width="140px"
          @change="loadAnalysisData"
          @symbols-loaded="onSymbolsLoaded"
        />
        <el-button
          type="primary"
          :loading="loading"
          @click="loadAnalysisData"
        >
          <el-icon><Refresh /></el-icon>
          刷新数据
        </el-button>
      </div>
    </div>

    <LoadErrorPlaceholder
      :loading="initialLoading"
      :error="loadError"
      :empty="!initialLoading && !loadError && !marketStore.symbols.length"
      :rows="8"
      @retry="loadAnalysisData"
    >
    <!-- 综合分析报告卡片 -->
    <el-row :gutter="16" class="report-section">
      <el-col :span="24">
        <AnalysisReportCard
          :symbol="selectedSymbol"
          :last-update-time="lastUpdateTime"
          :trend="trendData"
          :sentiment="sentimentData"
          :volatility="volatilityData"
        />
      </el-col>
    </el-row>

    <!-- 技术指标详情 -->
    <div style="margin-top: 16px">
      <TechnicalIndicatorsPanel :indicators="indicators" :current-price="currentPrice" />
    </div>

    <!-- 支撑位压力位 -->
    <el-row
      :gutter="16"
      style="margin-top: 16px"
    >
      <el-col
        :xs="24"
        :lg="12"
      >
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">📍 支撑位与压力位</span>
            </div>
          </template>
          <div class="levels-container">
            <div class="levels-section resistance">
              <div class="levels-title">
                压力位 (阻力)
              </div>
              <div
                v-for="(level, idx) in levels.resistance"
                :key="'r'+idx"
                class="level-item"
              >
                <span class="level-price">${{ formatPrice(typeof level === 'object' ? level.price : level) }}</span>
                <el-progress 
                  :percentage="typeof level === 'object' ? (level.strength || 70) : 70" 
                  :stroke-width="6"
                  color="#ef4444"
                  :show-text="false"
                  style="width: 100px"
                />
                <span class="level-strength">{{ typeof level === 'object' ? level.strength : '强' }}</span>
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
              <div class="levels-title">
                支撑位
              </div>
              <div
                v-for="(level, idx) in levels.support"
                :key="'s'+idx"
                class="level-item"
              >
                <span class="level-price">${{ formatPrice(typeof level === 'object' ? level.price : level) }}</span>
                <el-progress 
                  :percentage="typeof level === 'object' ? (level.strength || 70) : 70" 
                  :stroke-width="6"
                  color="#10b981"
                  :show-text="false"
                  style="width: 100px"
                />
                <span class="level-strength">{{ typeof level === 'object' ? level.strength : '强' }}</span>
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

      <!-- 相关性分析 -->
      <el-col
        :xs="24"
        :lg="12"
      >
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">🔗 币种相关性矩阵</span>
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
                    v-for="s in symbols"
                    :key="s"
                  >
                    {{ s.replace('-USDT','') }}
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="(row, i) in correlationMatrix"
                  :key="i"
                >
                  <td class="row-header">
                    {{ symbols[i]?.replace('-USDT','') }}
                  </td>
                  <td
                    v-for="(val, j) in row"
                    :key="j" 
                    :class="getCorrelationClass(val)"
                    :style="{ backgroundColor: getCorrelationColor(val) }"
                  >
                    {{ val?.toFixed(2) || '-' }}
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

    <!-- 异常检测 (EWMA/CUSUM) -->
    <el-row
      :gutter="16"
      style="margin-top: 16px"
    >
      <el-col
        :xs="24"
        :lg="24"
      >
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">🚨 异常检测 (EWMA/CUSUM)</span>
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
                  :data="(anomalyData.priceAnomalies || []).slice(-5).reverse()"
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
                  :data="(anomalyData.volumeAnomalies || []).slice(-5).reverse()"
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

    <!-- 模型信号与漂移监控 -->
    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :xs="24" :lg="24">
        <ModelSignalDriftPanel :signals="modelSignals" :drifts="modelDrifts" />
      </el-col>
    </el-row>

    <!-- 回测归因分析 -->
    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :xs="24" :lg="24">
        <BacktestAttributionPanel
          :data="attributionData"
          :loading="attributionLoading"
          @load="loadAttributionById"
        />
      </el-col>
    </el-row>

    <!-- 价格走势对比 -->
    <el-row
      :gutter="16"
      style="margin-top: 16px"
    >
      <el-col :span="24">
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <div class="header-left">
                <span class="card-title">📈 多币种价格走势对比</span>
                <el-tag
                  size="small"
                  type="info"
                >
                  以首点价格为基准100%
                </el-tag>
              </div>
              <div class="header-right">
                <el-checkbox-group
                  v-model="selectedCompareSymbols"
                  size="small"
                >
                  <el-checkbox-button
                    v-for="s in symbols"
                    :key="s"
                    :value="s"
                  >
                    {{ s.replace('-USDT','') }}
                  </el-checkbox-button>
                </el-checkbox-group>
              </div>
            </div>
          </template>
          <div
            ref="priceChartRef"
            style="height: 400px"
          />
        </el-card>
      </el-col>
    </el-row>
    </LoadErrorPlaceholder>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onUnmounted, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Refresh, QuestionFilled } from '@element-plus/icons-vue'
// ECharts tree-shaken imports
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  LegendComponent
} from 'echarts/components'

use([CanvasRenderer, LineChart, GridComponent, TooltipComponent, LegendComponent])
import { formatDateTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { formatPrice, formatNumber } from '@/utils/formatters'
import { useECharts } from '@/composables/useECharts'
import { useMarketStore } from '@/stores'
import SymbolSelector from '@/components/SymbolSelector.vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import AnalysisReportCard from '@/components/AnalysisReportCard.vue'
import TechnicalIndicatorsPanel from '@/components/TechnicalIndicatorsPanel.vue'
import ModelSignalDriftPanel from '@/components/ModelSignalDriftPanel.vue'
import BacktestAttributionPanel from '@/components/BacktestAttributionPanel.vue'
import { 
  getTrendAnalysis, 
  getTechnicalIndicators, 
  getSupportResistanceLevels,
  getMarketSentiment,
  getVolatilityAnalysis,
  getCorrelationAnalysis,
  detectAnomalies,
  getBacktestAttributionV2,
  getModelSignals,
  getModelDrift
} from '@/api/analysis'
import { getKlineData } from '@/api/market'

// 状态
const loading = ref(false)
const initialLoading = ref(true)
const loadError = ref(false)
const systemStatus = ref('healthy')
const marketStore = useMarketStore()
// Two-way bind to Pinia for cross-view state sharing
const selectedSymbol = computed({
  get: () => marketStore.selectedSymbol,
  set: (val) => marketStore.setSelectedSymbol(val)
})
// 统一使用 BASE-QUOTE 格式（与后端/数据库一致）
const symbols = computed(() => marketStore.symbols)
const selectedCompareSymbols = ref([...marketStore.symbols])

const onSymbolsLoaded = (loadedSymbols) => {
  marketStore.symbols = loadedSymbols
  selectedCompareSymbols.value = [...loadedSymbols]
}

const lastUpdateTime = ref(new Date())
const currentPrice = ref(0)
const attributionLoading = ref(false)
const attributionData = ref(null)

// 分析数据
const trendData = reactive({ direction: '', strength: '', priceChange: 0 })
const sentimentData = reactive({ sentiment: '', score: 0 })
const volatilityData = reactive({ current: 0, average: 0 })
const indicators = reactive({ rsi: 0, macd: {}, bollinger: {}, kdj: {} })
const levels = reactive({ support: [], resistance: [] })
const correlationMatrix = ref([])
const priceCompareData = ref({})
const anomalyData = reactive({
  method: '',
  windowMinutes: 0,
  totalAnomalies: 0,
  priceAnomalies: [],
  volumeAnomalies: []
})
const modelSignals = ref([])
const modelDrifts = ref([])

// 图表（使用 useECharts 组合式函数）
const { chartRef: priceChartRef, setOption: setPriceChartOption } = useECharts()

// 方法
const formatTime = (date) => {
  return formatDateTime(date, { showDate: true, showSeconds: true })
}

const formatPercent = (val) => {
  if (val === null || val === undefined) return '-'
  return (val * 100).toFixed(2) + '%'
}

const formatPercentValue = (val) => {
  if (val === null || val === undefined) return '-'
  return Number(val).toFixed(2) + '%'
}

const formatVolatility = (val) => {
  if (val === null || val === undefined || val === 0) return '0.00%'
  return Number(val).toFixed(2) + '%'
}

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

// 加载分析数据
const loadAnalysisData = async () => {
  loading.value = true
  loadError.value = false
  try {
    // 并行请求所有分析数据
    const [trendRes, indicatorsRes, levelsRes, sentimentRes, volatilityRes, correlationRes, anomalyRes, modelSignalsRes, modelDriftRes] = await Promise.allSettled([
      getTrendAnalysis(selectedSymbol.value, 60),
      getTechnicalIndicators(selectedSymbol.value),
      getSupportResistanceLevels(selectedSymbol.value, 24),
      getMarketSentiment(selectedSymbol.value),
      getVolatilityAnalysis(selectedSymbol.value, 24),
      getCorrelationAnalysis(symbols.value, 24),
      detectAnomalies(selectedSymbol.value, 60),
      getModelSignals(selectedSymbol.value),
      getModelDrift(selectedSymbol.value)
    ])

    // 处理趋势数据 - request拦截器已解包，value直接是数据
    if (trendRes.status === 'fulfilled' && trendRes.value) {
      const data = trendRes.value.data || trendRes.value
      trendData.direction = data.direction || data.trend || ''
      trendData.strength = data.strength || 50
      // 计算价格变化: (currentPrice - ma20) / ma20
      if (data.currentPrice && data.ma20) {
        trendData.priceChange = (data.currentPrice - data.ma20) / data.ma20
      } else {
        trendData.priceChange = data.priceChange || data.changePercent || 0
      }
      currentPrice.value = data.currentPrice || 0
    }

    // 处理技术指标
    if (indicatorsRes.status === 'fulfilled' && indicatorsRes.value) {
      const data = indicatorsRes.value.data || indicatorsRes.value
      indicators.rsi = data.rsi || data.RSI || 50
      indicators.macd = data.macd || data.MACD || {}
      indicators.bollinger = data.bollinger || data.bollingerBands || {}
      indicators.kdj = data.kdj || data.KDJ || {}
    }

    // 处理支撑压力位 - 后端返回单个值，转换为数组
    if (levelsRes.status === 'fulfilled' && levelsRes.value) {
      const data = levelsRes.value.data || levelsRes.value
      // 后端返回 { support: number, resistance: number, currentPrice: number }
      levels.support = data.supportLevels || (data.support ? [data.support] : [])
      levels.resistance = data.resistanceLevels || (data.resistance ? [data.resistance] : [])
      if (data.currentPrice) {
        currentPrice.value = data.currentPrice
      }
    }

    // 处理市场情绪 - 后端返回 { sentiment: '乐观', trend: '上涨', rsi: number }
    if (sentimentRes.status === 'fulfilled' && sentimentRes.value) {
      const data = sentimentRes.value.data || sentimentRes.value
      sentimentData.sentiment = data.sentiment || 'NEUTRAL'
      // 根据RSI计算情绪分数 (0-100)
      sentimentData.score = data.score || data.sentimentScore || Math.round(data.rsi || 50)
    }

    // 处理波动率
    if (volatilityRes.status === 'fulfilled' && volatilityRes.value) {
      const data = volatilityRes.value.data || volatilityRes.value
      volatilityData.current = data.currentVolatility || data.volatility || 0
      volatilityData.average = data.averageVolatility || data.average || 0
    }

    // 处理相关性矩阵
    if (correlationRes.status === 'fulfilled' && correlationRes.value) {
      const data = correlationRes.value.data || correlationRes.value
      if (Array.isArray(data.matrix)) {
        correlationMatrix.value = data.matrix
      } else if (data.correlations) {
        // 构建矩阵
        const matrix = symbols.value.map(() => symbols.value.map(() => 1))
        correlationMatrix.value = matrix
      }
    }

    if (anomalyRes.status === 'fulfilled' && anomalyRes.value) {
      const data = anomalyRes.value.data || anomalyRes.value
      anomalyData.method = data.method || 'EWMA/CUSUM'
      anomalyData.windowMinutes = data.windowMinutes || 0
      anomalyData.totalAnomalies = data.totalAnomalies || 0
      anomalyData.priceAnomalies = data.priceAnomalies || []
      anomalyData.volumeAnomalies = data.volumeAnomalies || []
    }

    if (modelSignalsRes.status === 'fulfilled' && modelSignalsRes.value) {
      const data = modelSignalsRes.value.data || modelSignalsRes.value
      modelSignals.value = data.items || data.signals || data || []
    }

    if (modelDriftRes.status === 'fulfilled' && modelDriftRes.value) {
      const data = modelDriftRes.value.data || modelDriftRes.value
      modelDrifts.value = data.items || data.drifts || data || []
    }

    lastUpdateTime.value = new Date()
    systemStatus.value = 'healthy'
  } catch (error) {
    console.error('加载分析数据失败:', error)
    loadError.value = error.message || '分析数据加载失败'
    systemStatus.value = 'warning'
  } finally {
    loading.value = false
  }
}

// 加载回测归因 — called from BacktestAttributionPanel emit
const loadAttributionById = async (runId) => {
  const id = runId?.trim()
  if (!id) {
    ElMessage.warning('请输入回测 Run ID')
    return
  }
  attributionLoading.value = true
  try {
    const res = await getBacktestAttributionV2(id)
    const data = res?.data || res
    if (!data) {
      ElMessage.warning('未找到回测归因数据')
      attributionData.value = null
      return
    }
    attributionData.value = data
  } catch (error) {
    console.warn('加载回测归因失败:', error)
    ElMessage.error('加载回测归因失败')
    attributionData.value = null
  } finally {
    attributionLoading.value = false
  }
}

// 加载价格对比数据 - 使用1分钟数据
const loadPriceCompareData = async () => {
  const promises = selectedCompareSymbols.value.map(async (symbol) => {
    try {
      // 使用1m间隔，获取最近60个数据点（约1小时）
      const res = await getKlineData(symbol, '1m', { limit: 60 })
      return { symbol, data: res.data || [] }
    } catch {
      return { symbol, data: [] }
    }
  })
  
  const results = await Promise.all(promises)
  const chartData = {}
  results.forEach(r => {
    chartData[r.symbol] = r.data
  })
  priceCompareData.value = chartData
  renderPriceChart()
}

// 渲染价格对比图表
const renderPriceChart = () => {
  if (!priceChartRef.value) return
  
  const colors = ['#3b82f6', '#10b981', '#f59e0b', '#ef4444']
  const series = []
  let xAxisData = []

  selectedCompareSymbols.value.forEach((symbol, idx) => {
    const klines = priceCompareData.value[symbol] || []
    if (klines.length === 0) return

    // 以第一个价格为基准计算百分比
    const basePrice = klines[0]?.close || klines[0]?.closePrice || 1
    const data = klines.map(k => {
      const price = k.close || k.closePrice || 0
      return ((price / basePrice - 1) * 100).toFixed(2)
    })

    if (xAxisData.length === 0) {
      xAxisData = klines.map(k => {
        return formatTimeOnly(parseDateTime(k.openTime || k.time), {
          showSeconds: false,
          fallback: '--:--'
        })
      })
    }

    series.push({
      name: symbol.replace('-USDT', ''),
      type: 'line',
      smooth: true,
      data,
      itemStyle: { color: colors[idx % colors.length] },
      lineStyle: { width: 2 }
    })
  })

  const option = {
    tooltip: {
      trigger: 'axis',
      formatter: (params) => {
        let result = params[0]?.axisValue + '<br/>'
        params.forEach(p => {
          result += `${p.marker} ${p.seriesName}: ${p.value}%<br/>`
        })
        return result
      }
    },
    legend: {
      data: selectedCompareSymbols.value.map(s => s.replace('-USDT', '')),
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
  }

  setPriceChartOption(option)
}

// 监听对比币种变化
watch(selectedCompareSymbols, () => {
  loadPriceCompareData()
})

// 定时刷新
let refreshTimer = null

onMounted(async () => {
  try {
    await loadAnalysisData()
    loadPriceCompareData()
    refreshTimer = setInterval(loadAnalysisData, 60000)
  } catch (e) {
    console.error('Analysis initial load failed:', e)
    loadError.value = e.message || '分析数据加载失败'
  } finally {
    initialLoading.value = false
  }
})

onUnmounted(() => {
  if (refreshTimer) clearInterval(refreshTimer)
  // useECharts handles cleanup automatically
})
</script>

<style scoped>
.analysis-view {
  padding: 0;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
  padding: 16px 20px;
  background: #fff;
  border-radius: 8px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.05);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.header-left h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: #1e293b;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  justify-content: flex-end;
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

.update-time {
  font-size: 12px;
  color: #94a3b8;
}

/* 综合报告: now owned by AnalysisReportCard */

/* 归因统计卡片：now owned by BacktestAttributionPanel */

/* 指标卡片：now owned by TechnicalIndicatorsPanel */

/* 支撑压力位 */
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

/* 相关性矩阵 */
.correlation-matrix {
  overflow-x: auto;
}

.correlation-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.correlation-table th, .correlation-table td {
  padding: 10px;
  text-align: center;
  border: 1px solid #e2e8f0;
}

.correlation-table th {
  background: #f8fafc;
  font-weight: 600;
  color: #334155;
}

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

/* 文字颜色 */
.text-success { color: #10b981; }
.text-danger { color: #ef4444; }
.text-warning { color: #f59e0b; }

/* 响应式 */
@media (max-width: 768px) {
  .page-header {
    flex-direction: column;
    gap: 12px;
  }
  
  .header-left {
    width: 100%;
    justify-content: space-between;
  }

  .header-right {
    width: 100%;
    justify-content: flex-start;
  }
}
</style>
