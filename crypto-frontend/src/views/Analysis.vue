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
        <el-segmented
          v-model="selectedModelTimeframe"
          :options="modelTimeframeOptions"
          size="default"
          @change="loadAnalysisData"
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
    <el-row :gutter="16" class="ops-section">
      <el-col :xs="24" :lg="12">
        <el-card shadow="hover" class="pipeline-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">🩺 数据管道体征</span>
              <el-tag :type="getStatusTagType(pipelineSnapshot.overallStatus)" size="small">
                {{ formatStatusText(pipelineSnapshot.overallStatus) }}
              </el-tag>
            </div>
          </template>
          <div class="pipeline-grid">
            <div class="pipeline-item">
              <div class="pipeline-label">Kafka</div>
              <div class="pipeline-value">{{ formatNumber(pipelineSnapshot.kafkaMessagesReceived) }}</div>
              <div class="pipeline-meta">
                <el-tag :type="getStatusTagType(pipelineSnapshot.kafkaStatus)" size="small">
                  {{ formatStatusText(pipelineSnapshot.kafkaStatus) }}
                </el-tag>
                <span>Lag {{ formatNumber(pipelineSnapshot.kafkaLag) }}</span>
              </div>
            </div>
            <div class="pipeline-item">
              <div class="pipeline-label">Flink</div>
              <div class="pipeline-value">{{ formatNumber(pipelineSnapshot.flinkProcessed) }}</div>
              <div class="pipeline-meta">
                <el-tag :type="getStatusTagType(pipelineSnapshot.flinkStatus)" size="small">
                  {{ formatStatusText(pipelineSnapshot.flinkStatus) }}
                </el-tag>
              </div>
            </div>
            <div class="pipeline-item">
              <div class="pipeline-label">ClickHouse</div>
              <div class="pipeline-value">{{ formatNumber(pipelineSnapshot.clickhouseRecordsWritten) }}</div>
              <div class="pipeline-meta">
                <el-tag :type="getStatusTagType(pipelineSnapshot.clickhouseStatus)" size="small">
                  {{ formatStatusText(pipelineSnapshot.clickhouseStatus) }}
                </el-tag>
                <span>{{ Number(pipelineSnapshot.clickhouseWritesPerSecond || 0).toFixed(2) }}/s</span>
              </div>
            </div>
            <div class="pipeline-item">
              <div class="pipeline-label">最近写入</div>
              <div class="pipeline-value">{{ formatAgeSeconds(pipelineSnapshot.clickhouseLastWriteTime) }}</div>
              <div class="pipeline-meta">
                <span>全链路状态由 `/v2/monitor/pipeline` 提供</span>
              </div>
            </div>
          </div>
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="12">
        <DataQualityPanel
          :stats="dqStats"
          :source-health="sourceHealth"
          :quarantine="dqQuarantine"
          :incident="dqIncident"
          :remediation="dqRemediation"
          :remediation-history="dqRemediationHistory"
          :manual-override="dqManualOverride"
          :acknowledgement="dqAcknowledgement"
          :dq-trend="dqTrend"
          :source-trend="sourceTrend"
        />
      </el-col>
    </el-row>

    <!-- 综合分析报告卡片 -->
    <el-row :gutter="16" class="report-section">
      <el-col :xs="24" :lg="16">
        <AnalysisReportCard
          :symbol="selectedSymbol"
          :last-update-time="lastUpdateTime"
          :trend="trendData"
          :sentiment="sentimentData"
          :volatility="volatilityData"
        />
      </el-col>
      <el-col :xs="24" :lg="8">
        <SentimentDriversPanel :sentiment="sentimentData" />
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

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :xs="24" :lg="24">
        <ModelOutcomePanel
          :summary="modelOutcomeSummary"
          :items="modelOutcomes"
          :scorecards="modelOutcomeScorecards"
          :active-scorecards="modelActiveOutcomeScorecards"
          :recommendation="modelOutcomeRecommendation"
          :gate="modelGate"
          :gate-history="modelGateHistory"
        />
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
import ModelOutcomePanel from '@/components/ModelOutcomePanel.vue'
import SentimentDriversPanel from '@/components/SentimentDriversPanel.vue'
import BacktestAttributionPanel from '@/components/BacktestAttributionPanel.vue'
import DataQualityPanel from '@/components/DataQualityPanel.vue'
import { 
  getComprehensiveReport,
  getCorrelationAnalysis,
  getQualityReport,
  getPipelineStatus,
  getBacktestAttributionV2,
  getModelSignals,
  getModelDrift,
  getModelOutcomes,
  getModelOutcomeScorecard
} from '@/api/analysis'
import { getKlineData } from '@/api/market'

// 状态
const loading = ref(false)
const initialLoading = ref(true)
const loadError = ref(false)
const marketStore = useMarketStore()
// Two-way bind to Pinia for cross-view state sharing
const selectedSymbol = computed({
  get: () => marketStore.selectedSymbol,
  set: (val) => marketStore.setSelectedSymbol(val)
})
// 统一使用 BASE-QUOTE 格式（与后端/数据库一致）
const symbols = computed(() => marketStore.symbols)
const selectedCompareSymbols = ref([...marketStore.symbols])
const selectedModelTimeframe = ref('1m')
const modelTimeframeOptions = ['1m', '5m', '15m', '1h']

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
const sentimentData = reactive({ sentiment: '', score: 0, signal: '', drivers: [] })
const volatilityData = reactive({ current: 0, average: 0 })
const indicators = reactive({ rsi: 0, macd: {}, bollinger: {}, kdj: {} })
const levels = reactive({ support: [], resistance: [] })
const correlationMatrix = ref([])
const priceCompareData = ref({})
const dqStats = reactive({ avgScore: 0, missingRate: 0, outlierRate: 0, coverage: 0 })
const sourceHealth = reactive({
  globalCoverage: 0,
  degradedSymbols: 0,
  healthySymbols: 0,
  activeSymbols: 0,
  status: 'STARTING'
})
const dqQuarantine = reactive({
  totalLast24h: 0,
  total: 0,
  affectedSymbols: 0,
  latestAt: 0,
  topReason: ''
})
const dqIncident = reactive({
  status: 'STARTING',
  severity: 'INFO',
  statusReason: 'not-evaluated-yet',
  recentQuarantinedEvents: 0
})
const dqRemediation = reactive({
  active: false,
  action: 'NONE',
  exchange: '',
  forceLoadShedding: false,
  suppressedSymbolCount: 0,
  reason: 'not-evaluated-yet'
})
const dqRemediationHistory = ref([])
const dqManualOverride = reactive({
  active: false,
  action: 'AUTO',
  exchange: '',
  operator: '',
  ticketId: '',
  note: ''
})
const dqAcknowledgement = reactive({
  active: false,
  operator: '',
  ticketId: '',
  note: '',
  incidentStatus: 'PASS'
})
const dqTrend = ref([])
const sourceTrend = ref([])
const pipelineSnapshot = reactive({
  overallStatus: 'STARTING',
  kafkaStatus: 'STARTING',
  kafkaMessagesReceived: 0,
  kafkaLag: 0,
  flinkStatus: 'STARTING',
  flinkProcessed: 0,
  clickhouseStatus: 'STARTING',
  clickhouseRecordsWritten: 0,
  clickhouseWritesPerSecond: 0,
  clickhouseLastWriteTime: 0
})
const anomalyData = reactive({
  method: '',
  windowMinutes: 0,
  totalAnomalies: 0,
  priceAnomalies: [],
  volumeAnomalies: []
})
const modelSignals = ref([])
const modelDrifts = ref([])
const modelOutcomes = ref([])
const modelOutcomeScorecards = ref([])
const modelActiveOutcomeScorecards = ref([])
const modelOutcomeSummary = reactive({
  hitCount: 0,
  missCount: 0,
  neutralCount: 0,
  hitRate: 0,
  avgReturnBps: 0,
  avgAlignedReturnBps: 0,
  horizonMinutes: 0,
  pathType: 'ACTIVE'
})
const modelOutcomeRecommendation = reactive({
  status: 'NO_DATA',
  recommendedModel: '',
  reason: 'no-scorecard-data'
})
const modelGate = reactive({
  gateStatus: 'NO_DATA',
  gateAction: 'HOLD_BASELINE',
  selectedModel: '',
  recommendedModel: '',
  switchAllowed: false
})
const modelGateHistory = ref([])
const systemStatus = computed(() => {
  const pipelineHealthy = ['HEALTHY', 'RUNNING'].includes(String(pipelineSnapshot.overallStatus || '').toUpperCase())
  const dqHealthy = dqStats.avgScore >= 0.75 && sourceHealth.globalCoverage >= 0.67
  return pipelineHealthy && dqHealthy ? 'healthy' : 'warning'
})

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
const getStatusTagType = (status) => {
  switch (String(status || '').toUpperCase()) {
    case 'HEALTHY':
    case 'RUNNING':
      return 'success'
    case 'DEGRADED':
    case 'WARNING':
      return 'warning'
    case 'ERROR':
    case 'FAILED':
      return 'danger'
    default:
      return 'info'
  }
}

const formatStatusText = (status) => {
  switch (String(status || '').toUpperCase()) {
    case 'HEALTHY':
      return '健康'
    case 'RUNNING':
      return '运行中'
    case 'DEGRADED':
      return '降级'
    case 'WARNING':
      return '告警'
    case 'ERROR':
      return '异常'
    case 'FAILED':
      return '失败'
    case 'STARTING':
      return '启动中'
    default:
      return status || '未知'
  }
}

const formatAgeSeconds = (timestamp) => {
  if (!timestamp) return '-'
  const ageMs = Math.max(Date.now() - Number(timestamp), 0)
  return `${Math.round(ageMs / 1000)}s`
}

const applyComprehensiveReport = (payload) => {
  const data = payload?.data || payload || {}
  const trend = data.trend || {}
  const technicals = data.indicators || {}
  const levelData = data.levels || {}
  const sentiment = data.sentiment || {}
  const volatility = data.volatility || {}
  const anomalies = data.anomalies || {}
  const current = trend.currentPrice || levelData.currentPrice || currentPrice.value || 0

  trendData.direction = trend.direction || trend.trend || ''
  trendData.strength = trend.strength || 50
  if (trend.currentPrice && trend.ma20) {
    trendData.priceChange = (trend.currentPrice - trend.ma20) / trend.ma20
  } else {
    trendData.priceChange = trend.priceChange || trend.changePercent || 0
  }

  indicators.rsi = technicals.rsi || technicals.RSI || 50
  const macd = technicals.macd || technicals.MACD || {}
  indicators.macd = {
    ...macd,
    histogram: macd.histogram ?? macd.macd ?? 0
  }
  indicators.bollinger = technicals.bollinger || technicals.bollingerBands || {}
  indicators.kdj = technicals.kdj || technicals.KDJ || {}

  levels.support = levelData.supportLevels || (levelData.support ? [levelData.support] : [])
  levels.resistance = levelData.resistanceLevels || (levelData.resistance ? [levelData.resistance] : [])

  sentimentData.sentiment = sentiment.sentiment || 'NEUTRAL'
  sentimentData.score = sentiment.score || sentiment.sentimentScore || Math.round(sentiment.rsi || indicators.rsi || 50)
  sentimentData.signal = sentiment.signal || ''
  sentimentData.drivers = sentiment.drivers || []

  volatilityData.current = volatility.currentVolatility || volatility.volatility || 0
  volatilityData.average = volatility.averageVolatility || volatility.average || 0

  anomalyData.method = anomalies.method || 'EWMA/CUSUM'
  anomalyData.windowMinutes = anomalies.windowMinutes || 0
  anomalyData.totalAnomalies = anomalies.totalAnomalies || 0
  anomalyData.priceAnomalies = anomalies.priceAnomalies || []
  anomalyData.volumeAnomalies = anomalies.volumeAnomalies || []

  currentPrice.value = current
  lastUpdateTime.value = data.generatedAt ? new Date(data.generatedAt) : new Date()
}

const applyCorrelationMatrix = (payload) => {
  const data = payload?.data || payload || {}
  if (Array.isArray(data.matrix)) {
    correlationMatrix.value = data.matrix
    return
  }
  if (Array.isArray(symbols.value) && symbols.value.length > 0) {
    correlationMatrix.value = symbols.value.map(() => symbols.value.map(() => 1))
    return
  }
  correlationMatrix.value = []
}

const applyQualityReport = (payload) => {
  const data = payload?.data || payload || {}
  const latestSource = data.latestSourceHealth || {}

  dqStats.avgScore = Number(data.avgDqScore || 0)
  dqStats.missingRate = Number(data.avgMissingRate || 0)
  dqStats.outlierRate = Number(data.avgOutlierRate || 0)
  dqStats.coverage = Number(data.avgCoverage || 0)

  sourceHealth.globalCoverage = Number(data.avgSourceCoverage ?? latestSource.global_coverage ?? latestSource.globalCoverage ?? 0)
  sourceHealth.degradedSymbols = Number(latestSource.degraded_symbols ?? latestSource.degradedSymbols ?? 0)
  sourceHealth.healthySymbols = Number(latestSource.healthy_symbols ?? latestSource.healthySymbols ?? 0)
  sourceHealth.activeSymbols = Number(latestSource.active_symbols ?? latestSource.activeSymbols ?? 0)
  sourceHealth.status = latestSource.status || 'STARTING'

  const quarantineSummary = data.quarantineSummary || {}
  const quarantineReasons = data.quarantineReasons || []
  const incident = data.incident || {}
  const remediation = data.remediation || {}
  const manualOverride = data.manualOverride || {}
  const acknowledgement = data.acknowledgement || {}
  dqRemediationHistory.value = Array.isArray(data.remediationHistory) ? data.remediationHistory : []
  dqQuarantine.totalLast24h = Number(quarantineSummary.quarantined_last_24h || quarantineSummary.quarantinedLast24h || 0)
  dqQuarantine.total = Number(quarantineSummary.total_quarantined || quarantineSummary.totalQuarantined || 0)
  dqQuarantine.affectedSymbols = Number(quarantineSummary.affected_symbols || quarantineSummary.affectedSymbols || 0)
  dqQuarantine.latestAt = quarantineSummary.latest_quarantined_at || quarantineSummary.latestQuarantinedAt || 0
  dqQuarantine.topReason = quarantineReasons[0]?.reason_code || quarantineReasons[0]?.reasonCode || ''
  dqIncident.status = incident.status || 'STARTING'
  dqIncident.severity = incident.severity || 'INFO'
  dqIncident.statusReason = incident.statusReason || 'stable'
  dqIncident.recentQuarantinedEvents = Number(incident.recentQuarantinedEvents || 0)
  dqRemediation.active = Boolean(remediation.active)
  dqRemediation.action = remediation.action || 'NONE'
  dqRemediation.exchange = remediation.exchange || ''
  dqRemediation.forceLoadShedding = Boolean(remediation.forceLoadShedding)
  dqRemediation.suppressedSymbolCount = Number(remediation.suppressedSymbolCount || 0)
  dqRemediation.reason = remediation.reason || 'stable'
  dqManualOverride.active = Boolean(manualOverride.active)
  dqManualOverride.action = manualOverride.action || 'AUTO'
  dqManualOverride.exchange = manualOverride.exchange || ''
  dqManualOverride.operator = manualOverride.operator || ''
  dqManualOverride.ticketId = manualOverride.ticketId || ''
  dqManualOverride.note = manualOverride.note || ''
  dqAcknowledgement.active = Boolean(acknowledgement.active)
  dqAcknowledgement.operator = acknowledgement.operator || ''
  dqAcknowledgement.ticketId = acknowledgement.ticketId || ''
  dqAcknowledgement.note = acknowledgement.note || ''
  dqAcknowledgement.incidentStatus = acknowledgement.incidentStatus || 'PASS'

  dqTrend.value = [...(data.dqTrend || [])].reverse()
  sourceTrend.value = [...(data.sourceTrend || [])].reverse()
}

const applyPipelineStatus = (payload) => {
  const data = payload?.data || payload || {}
  const kafka = data.kafka || {}
  const flink = data.flink || {}
  const clickhouse = data.clickhouse || {}

  pipelineSnapshot.overallStatus = data.status || 'STARTING'
  pipelineSnapshot.kafkaStatus = kafka.status || 'STARTING'
  pipelineSnapshot.kafkaMessagesReceived = Number(kafka.messagesReceived || 0)
  pipelineSnapshot.kafkaLag = Number(kafka.consumerLag || kafka.lag || 0)
  pipelineSnapshot.flinkStatus = flink.status || 'STARTING'
  pipelineSnapshot.flinkProcessed = Number(flink.recordsProcessed || 0)
  pipelineSnapshot.clickhouseStatus = clickhouse.status || 'STARTING'
  pipelineSnapshot.clickhouseRecordsWritten = Number(clickhouse.recordsWritten || 0)
  pipelineSnapshot.clickhouseWritesPerSecond = Number(clickhouse.writesPerSecond || 0)
  pipelineSnapshot.clickhouseLastWriteTime = Number(clickhouse.lastWriteTime || 0)
}

const applyModelOutcomes = (payload) => {
  const data = payload?.data || payload || {}
  modelOutcomes.value = data.items || []
  modelOutcomeSummary.hitCount = Number(data.hitCount || 0)
  modelOutcomeSummary.missCount = Number(data.missCount || 0)
  modelOutcomeSummary.neutralCount = Number(data.neutralCount || 0)
  modelOutcomeSummary.hitRate = Number(data.hitRate || 0)
  modelOutcomeSummary.avgReturnBps = Number(data.avgReturnBps || 0)
  modelOutcomeSummary.avgAlignedReturnBps = Number(data.avgAlignedReturnBps || 0)
  modelOutcomeSummary.horizonMinutes = Number(data.horizonMinutes || 0)
  modelOutcomeSummary.pathType = data.pathType || 'ACTIVE'
}

const applyModelOutcomeScorecard = (payload) => {
  const data = payload?.data || payload || {}
  modelOutcomeScorecards.value = data.items || []
  modelActiveOutcomeScorecards.value = data.activeItems || []
  const recommendation = data.recommendation || {}
  const gate = data.gate || {}
  modelOutcomeRecommendation.status = recommendation.status || 'NO_DATA'
  modelOutcomeRecommendation.recommendedModel = recommendation.recommendedModel || ''
  modelOutcomeRecommendation.reason = recommendation.reason || 'no-scorecard-data'
  modelGate.gateStatus = gate.gateStatus || 'NO_DATA'
  modelGate.gateAction = gate.gateAction || 'HOLD_BASELINE'
  modelGate.selectedModel = gate.selectedModel || ''
  modelGate.recommendedModel = gate.recommendedModel || ''
  modelGate.switchAllowed = Boolean(gate.switchAllowed)
  modelGateHistory.value = Array.isArray(data.gateHistory) ? data.gateHistory : []
}

const loadPrimaryAnalysisData = async () => {
  const [reportRes, modelSignalsRes] = await Promise.allSettled([
    getComprehensiveReport(selectedSymbol.value),
    getModelSignals(selectedSymbol.value, '', 120, selectedModelTimeframe.value)
  ])

  if (reportRes.status === 'fulfilled' && reportRes.value) {
    applyComprehensiveReport(reportRes.value)
  } else {
    throw reportRes.reason || new Error('综合分析报告加载失败')
  }

  if (modelSignalsRes.status === 'fulfilled' && modelSignalsRes.value) {
    const data = modelSignalsRes.value.data || modelSignalsRes.value
    modelSignals.value = data.items || data.signals || data || []
  } else {
    console.warn('加载模型信号失败:', modelSignalsRes.reason)
  }
}

const loadGovernanceData = async () => {
  const canLoadCorrelation = Array.isArray(symbols.value) && symbols.value.length >= 2
  const [correlationRes, qualityRes, pipelineRes] = await Promise.allSettled([
    canLoadCorrelation ? getCorrelationAnalysis(symbols.value, 24) : Promise.resolve(null),
    getQualityReport({ limit: 120 }),
    getPipelineStatus()
  ])

  if (canLoadCorrelation && correlationRes.status === 'fulfilled' && correlationRes.value) {
    applyCorrelationMatrix(correlationRes.value)
  } else if (!canLoadCorrelation) {
    correlationMatrix.value = []
  }

  if (qualityRes.status === 'fulfilled' && qualityRes.value) {
    applyQualityReport(qualityRes.value)
  } else {
    console.warn('加载质量报告失败:', qualityRes.reason)
  }

  if (pipelineRes.status === 'fulfilled' && pipelineRes.value) {
    applyPipelineStatus(pipelineRes.value)
  } else {
    console.warn('加载管道状态失败:', pipelineRes.reason)
  }
}

const loadSlowModelData = async () => {
  const [driftRes, outcomeRes, scorecardRes] = await Promise.allSettled([
    getModelDrift(selectedSymbol.value),
    getModelOutcomes(selectedSymbol.value),
    getModelOutcomeScorecard(selectedSymbol.value)
  ])

  if (driftRes.status === 'fulfilled' && driftRes.value) {
    const data = driftRes.value?.data || driftRes.value
    modelDrifts.value = data.items || data.drifts || data || []
  } else {
    console.warn('加载模型漂移失败:', driftRes.reason)
  }

  if (outcomeRes.status === 'fulfilled' && outcomeRes.value) {
    applyModelOutcomes(outcomeRes.value)
  } else {
    console.warn('加载模型后验评估失败:', outcomeRes.reason)
  }

  if (scorecardRes.status === 'fulfilled' && scorecardRes.value) {
    applyModelOutcomeScorecard(scorecardRes.value)
  } else {
    console.warn('加载模型评分卡失败:', scorecardRes.reason)
  }
}

// 加载分析数据
const loadAnalysisData = async ({
  includeGovernance = true,
  includeDrift = true,
  includeCompare = true,
  silent = false
} = {}) => {
  if (!silent) {
    loading.value = true
    loadError.value = false
  }

  let primaryError = null
  try {
    await loadPrimaryAnalysisData()
  } catch (error) {
    primaryError = error
    console.error('加载分析主报告失败:', error)
  }

  const sidecarTasks = []
  if (includeGovernance) {
    sidecarTasks.push(loadGovernanceData())
  }
  if (includeDrift) {
    sidecarTasks.push(loadSlowModelData())
  }
  if (includeCompare) {
    sidecarTasks.push(loadPriceCompareData())
  }
  if (sidecarTasks.length > 0) {
    await Promise.allSettled(sidecarTasks)
  }

  if (primaryError && !silent) {
    loadError.value = primaryError.message || '分析数据加载失败'
  } else if (!primaryError) {
    loadError.value = false
  }

  if (!silent) {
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
  if (!selectedCompareSymbols.value.length) {
    priceCompareData.value = {}
    renderPriceChart()
    return
  }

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
let primaryRefreshTimer = null
let governanceRefreshTimer = null
let driftRefreshTimer = null
let compareRefreshTimer = null

onMounted(async () => {
  await loadAnalysisData({
    includeGovernance: true,
    includeDrift: true,
    includeCompare: true
  })
  initialLoading.value = false

  primaryRefreshTimer = setInterval(() => {
    loadAnalysisData({
      includeGovernance: false,
      includeDrift: false,
      includeCompare: false,
      silent: true
    })
  }, 60000)

  governanceRefreshTimer = setInterval(() => {
    loadGovernanceData()
  }, 180000)

  driftRefreshTimer = setInterval(() => {
    loadSlowModelData()
  }, 300000)

  compareRefreshTimer = setInterval(() => {
    loadPriceCompareData()
  }, 120000)
})

onUnmounted(() => {
  if (primaryRefreshTimer) clearInterval(primaryRefreshTimer)
  if (governanceRefreshTimer) clearInterval(governanceRefreshTimer)
  if (driftRefreshTimer) clearInterval(driftRefreshTimer)
  if (compareRefreshTimer) clearInterval(compareRefreshTimer)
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

.ops-section {
  margin-bottom: 16px;
}

.pipeline-card {
  min-height: 100%;
}

.pipeline-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.pipeline-item {
  background: #f8fafc;
  border-radius: 8px;
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.pipeline-label {
  font-size: 12px;
  color: #64748b;
  font-weight: 600;
}

.pipeline-value {
  font-size: 22px;
  font-weight: 700;
  color: #1e293b;
}

.pipeline-meta {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: #64748b;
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

  .pipeline-grid {
    grid-template-columns: 1fr;
  }
}
</style>
