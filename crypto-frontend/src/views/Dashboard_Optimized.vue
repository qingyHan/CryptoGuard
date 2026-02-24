<template>
  <div class="dashboard">
    <!-- 顶部：核心指标 + 数据流统计 -->
    <el-row
      :gutter="16"
      class="top-section"
    >
      <!-- 左侧：价格指标 -->
      <el-col
        :xs="24"
        :lg="16"
      >
        <el-row :gutter="12">
          <el-col
            :xs="12"
            :sm="6"
          >
            <div class="mini-card btc-card">
              <div class="mini-header">
                <span class="crypto-icon">₿</span>
                <span>BTC</span>
              </div>
              <div class="mini-price">
                <span class="currency">$</span>{{ formatPrice(coreData.btcPrice) }}
              </div>
              <div
                class="mini-change"
                :class="coreData.btcChange >= 0 ? 'up' : 'down'"
              >
                {{ coreData.btcChange >= 0 ? '+' : '' }}{{ (coreData.btcChange || 0).toFixed(2) }}%
              </div>
            </div>
          </el-col>
          <el-col
            :xs="12"
            :sm="6"
          >
            <div class="mini-card eth-card">
              <div class="mini-header">
                <span class="crypto-icon">Ξ</span>
                <span>ETH</span>
              </div>
              <div class="mini-price">
                <span class="currency">$</span>{{ formatPrice(coreData.ethPrice) }}
              </div>
              <div
                class="mini-change"
                :class="coreData.ethChange >= 0 ? 'up' : 'down'"
              >
                {{ coreData.ethChange >= 0 ? '+' : '' }}{{ (coreData.ethChange || 0).toFixed(2) }}%
              </div>
            </div>
          </el-col>
          <el-col
            :xs="12"
            :sm="6"
          >
            <div
              class="mini-card alert-card clickable"
              @click="$router.push('/alerts')"
            >
              <div class="mini-header">
                <el-icon><BellFilled /></el-icon>
                <span>预警</span>
              </div>
              <div class="mini-price">
                {{ coreData.activeAlerts }}
              </div>
              <div class="mini-detail">
                <span class="critical">严重:{{ coreData.criticalAlerts }}</span>
                <span class="high">高:{{ coreData.highAlerts }}</span>
              </div>
            </div>
          </el-col>
          <el-col
            :xs="12"
            :sm="6"
          >
            <div class="mini-card system-card">
              <div class="mini-header">
                <el-icon><Connection /></el-icon>
                <span>状态</span>
              </div>
              <el-tag
                :type="systemStatusType"
                effect="dark"
                size="small"
              >
                {{ systemStatusText }}
              </el-tag>
              <div class="mini-services">
                <el-tooltip
                  :content="'数据采集: ' + getStatusText(serviceStatus.collector)"
                  placement="top"
                >
                  <span :class="'dot-' + serviceStatus.collector" />
                </el-tooltip>
                <el-tooltip
                  :content="'Flink: ' + getStatusText(serviceStatus.flink)"
                  placement="top"
                >
                  <span :class="'dot-' + serviceStatus.flink" />
                </el-tooltip>
                <el-tooltip
                  :content="'API: ' + getStatusText(serviceStatus.api)"
                  placement="top"
                >
                  <span :class="'dot-' + serviceStatus.api" />
                </el-tooltip>
              </div>
              <div
                v-if="systemStatusType !== 'success'"
                class="error-info"
              >
                <template v-if="serviceStatus.collector !== 'healthy'">
                  采集异常
                </template>
                <template v-if="serviceStatus.flink !== 'healthy'">
                  Flink异常
                </template>
                <template v-if="serviceStatus.api !== 'healthy'">
                  API异常
                </template>
              </div>
            </div>
          </el-col>
        </el-row>
      </el-col>
      
      <!-- 右侧：实时统计 -->
      <el-col
        :xs="24"
        :lg="8"
      >
        <div class="realtime-stats">
          <div class="stats-header">
            <span class="live-dot" />
            <span>实时数据流</span>
            <span class="update-time">{{ currentDateTime }}</span>
          </div>
          <div class="stats-row">
            <div class="stat-item">
              <span class="stat-label">吞吐量</span>
              <span class="stat-value highlight">{{ formatNumber(dataFlow.throughput) }}<small>条/秒</small></span>
            </div>
            <div class="stat-item">
              <span class="stat-label">总处理</span>
              <span class="stat-value">{{ formatNumber(dataFlow.totalProcessed) }}<small>条</small></span>
            </div>
            <div class="stat-item">
              <span class="stat-label">延迟</span>
              <span
                class="stat-value"
                :class="coreData.dataLatency > 100 ? 'warning' : ''"
              >{{ coreData.dataLatency }}<small>ms</small></span>
            </div>
          </div>
        </div>
      </el-col>
    </el-row>

    <!-- 数据流管道可视化 - 紧凑版 -->
    <div class="data-pipeline">
      <div class="pipeline-stage">
        <div class="stage-icon okx">
          <el-icon><Connection /></el-icon>
        </div>
        <div class="stage-text">
          <span class="name">OKX</span>
          <span class="value">{{ formatNumber(dataFlow.okxReceived) }}</span>
        </div>
      </div>
      <div class="pipeline-arrow">
        <svg
          width="40"
          height="20"
        ><path
          d="M0 10 L30 10 M25 5 L30 10 L25 15"
          stroke="#1890ff"
          fill="none"
          stroke-width="2"
        /></svg>
      </div>
      <div class="pipeline-stage">
        <div class="stage-icon kafka">
          <el-icon><FolderOpened /></el-icon>
        </div>
        <div class="stage-text">
          <span class="name">Kafka</span>
          <span class="value">{{ formatNumber(dataFlow.kafkaBuffered) }}</span>
        </div>
      </div>
      <div class="pipeline-arrow">
        <svg
          width="40"
          height="20"
        ><path
          d="M0 10 L30 10 M25 5 L30 10 L25 15"
          stroke="#52c41a"
          fill="none"
          stroke-width="2"
        /></svg>
      </div>
      <div class="pipeline-stage">
        <div class="stage-icon flink">
          <el-icon><DataLine /></el-icon>
        </div>
        <div class="stage-text">
          <span class="name">Flink</span>
          <span class="value">{{ formatNumber(dataFlow.flinkProcessed) }}</span>
        </div>
      </div>
      <div class="pipeline-arrow">
        <svg
          width="40"
          height="20"
        ><path
          d="M0 10 L30 10 M25 5 L30 10 L25 15"
          stroke="#722ed1"
          fill="none"
          stroke-width="2"
        /></svg>
      </div>
      <div class="pipeline-stage">
        <div class="stage-icon clickhouse">
          <el-icon><DocumentCopy /></el-icon>
        </div>
        <div class="stage-text">
          <span class="name">ClickHouse</span>
          <span class="value">{{ formatNumber(dataFlow.clickhouseStored) }}</span>
        </div>
      </div>
      <div class="pipeline-arrow">
        <svg
          width="40"
          height="20"
        ><path
          d="M0 10 L30 10 M25 5 L30 10 L25 15"
          stroke="#faad14"
          fill="none"
          stroke-width="2"
        /></svg>
      </div>
      <div class="pipeline-stage">
        <div class="stage-icon alert">
          <el-icon><BellFilled /></el-icon>
        </div>
        <div class="stage-text">
          <span class="name">预警</span>
          <span class="value alert-num">{{ dataFlow.alertsGenerated }}</span>
        </div>
      </div>
    </div>

    <!-- 数据质量概览 -->
    <el-row
      :gutter="16"
      class="dq-section"
    >
      <el-col
        :xs="24"
        :lg="24"
      >
        <div class="dq-panel">
          <div class="dq-header">
            <span class="title">数据质量（DQ）</span>
            <el-tag
              size="small"
              :type="dqStats.avgScore >= 0.9 ? 'success' : (dqStats.avgScore >= 0.75 ? 'warning' : 'danger')"
            >
              评分 {{ (dqStats.avgScore * 100).toFixed(1) }}%
            </el-tag>
          </div>
          <div class="dq-grid">
            <div class="dq-item">
              <div class="label">
                覆盖率
              </div>
              <div class="value">
                {{ (dqStats.coverage * 100).toFixed(1) }}%
              </div>
            </div>
            <div class="dq-item">
              <div class="label">
                源覆盖率
              </div>
              <div
                class="value"
                :class="sourceHealth.globalCoverage >= 0.67 ? '' : 'warning'"
              >
                {{ (sourceHealth.globalCoverage * 100).toFixed(1) }}%
              </div>
            </div>
            <div class="dq-item">
              <div class="label">
                缺失率
              </div>
              <div class="value warning">
                {{ (dqStats.missingRate * 100).toFixed(2) }}%
              </div>
            </div>
            <div class="dq-item">
              <div class="label">
                异常率
              </div>
              <div class="value danger">
                {{ (dqStats.outlierRate * 100).toFixed(2) }}%
              </div>
            </div>
            <div class="dq-item">
              <div class="label">
                采集质量
              </div>
              <div class="value">
                {{ dqStats.avgScore.toFixed(3) }}
              </div>
            </div>
            <div class="dq-item">
              <div class="label">
                降级交易对
              </div>
              <div
                class="value"
                :class="sourceHealth.degradedSymbols > 0 ? 'danger' : ''"
              >
                {{ sourceHealth.degradedSymbols }}/{{ sourceHealth.activeSymbols || 0 }}
              </div>
            </div>
          </div>
          <div class="dq-chart">
            <v-chart
              :option="dqTrendOption"
              style="height: 160px"
              autoresize
            />
          </div>
          <div class="dq-chart source-trend">
            <div class="trend-title">
              源覆盖率趋势
            </div>
            <v-chart
              :option="sourceTrendOption"
              style="height: 140px"
              autoresize
            />
          </div>
        </div>
      </el-col>
    </el-row>

    <!-- 实时价格走势图表 - 全宽显示 -->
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
                <el-select
                  v-model="selectedSymbol"
                  size="small"
                  style="width: 150px; margin-right: 10px"
                  @change="loadKlineData"
                >
                  <el-option
                    v-for="s in symbols"
                    :key="s"
                    :label="s.replace('-', '/')"
                    :value="s"
                  />
                </el-select>
                <el-button-group size="small">
                  <el-button
                    :type="priceInterval === '1m' ? 'primary' : 'default'"
                    @click="changePriceInterval('1m')"
                  >
                    1分钟
                  </el-button>
                  <el-button
                    :type="priceInterval === '5m' ? 'primary' : 'default'"
                    @click="changePriceInterval('5m')"
                  >
                    5分钟
                  </el-button>
                  <el-button
                    :type="priceInterval === '1h' ? 'primary' : 'default'"
                    @click="changePriceInterval('1h')"
                  >
                    1小时
                  </el-button>
                  <el-button
                    :type="priceInterval === '1d' ? 'primary' : 'default'"
                    @click="changePriceInterval('1d')"
                  >
                    1天
                  </el-button>
                </el-button-group>
              </div>
            </div>
          </template>
          <v-chart
            :option="priceChartOption"
            style="height: 400px"
            autoresize
          />
        </el-card>
      </el-col>
    </el-row>

    <!-- 最新预警列表 -->
    <el-row :gutter="20">
      <el-col :span="24">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>
                <span
                  v-if="latestAlerts.length > 0"
                  class="live-indicator"
                />
                最新预警
                <el-badge
                  v-if="unreadAlertCount > 0"
                  :value="unreadAlertCount"
                />
              </span>
              <el-button
                type="primary"
                size="small"
                @click="$router.push('/alerts')"
              >
                查看全部预警
              </el-button>
            </div>
          </template>
          <el-table
            :data="latestAlerts"
            stripe
            :row-class-name="getAlertRowClass"
          >
            <el-table-column
              prop="symbol"
              label="交易对"
              width="120"
            >
              <template #default="{ row }">
                <el-tag>{{ row.symbol }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column
              prop="alertType"
              label="类型"
              width="140"
            >
              <template #default="{ row }">
                <el-tag
                  :type="getAlertTypeTag(row.alertType)"
                  size="small"
                >
                  {{ getAlertTypeName(row.alertType) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              prop="message"
              label="预警信息"
              show-overflow-tooltip
            />
            <el-table-column
              prop="severity"
              label="严重程度"
              width="100"
            >
              <template #default="{ row }">
                <el-tag
                  :type="getSeverityType(row.severity)"
                  effect="dark"
                >
                  {{ getSeverityName(row.severity) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              prop="currentPrice"
              label="当前价格"
              width="120"
            >
              <template #default="{ row }">
                ${{ formatPrice(row.currentPrice) }}
              </template>
            </el-table-column>
            <el-table-column
              prop="triggerTime"
              label="触发时间"
              width="180"
            >
              <template #default="{ row }">
                {{ formatTimeAgo(row.triggerTime) }}
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onUnmounted, computed } from 'vue'
import { getMarketDataV2, getMarketKlineV2, getDqV2, getDqTrendV2, getSourceHealthV2, getSourceTrendV2 } from '@/api/market'
import { getAlerts } from '@/api/alert'
import { getUserSymbolPreferences } from '@/api/userPreference'
import { formatDateTime, formatMonthDayTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { BellFilled, Connection, FolderOpened, DataLine, DocumentCopy } from '@element-plus/icons-vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, PieChart } from 'echarts/charts'
import {
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent
} from 'echarts/components'

use([
  CanvasRenderer,
  LineChart,
  PieChart,
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent
])

// 核心数据
const coreData = reactive({
  btcPrice: 0,
  btcChange: 0,
  btcVolume: 0,
  ethPrice: 0,
  ethChange: 0,
  ethVolume: 0,
  activeAlerts: 0,
  newAlerts: 0,
  criticalAlerts: 0,
  highAlerts: 0,
  latestAlertTime: new Date(),
  dataLatency: 0
})

// 数据流统计
const dataFlow = reactive({
  throughput: 0,
  totalProcessed: 0,
  okxReceived: 0,
  kafkaBuffered: 0,
  flinkProcessed: 0,
  clickhouseStored: 0,
  alertsGenerated: 0
})

// 数据质量指标
const dqStats = reactive({
  avgScore: 0,
  missingRate: 0,
  outlierRate: 0,
  coverage: 0
})
const dqTrend = ref([])
const sourceTrend = ref([])

const sourceHealth = reactive({
  globalCoverage: 0,
  degradedSymbols: 0,
  healthySymbols: 0,
  activeSymbols: 0,
  expectedSources: 3,
  status: 'STARTING'
})

// 当前日期时间
const currentDateTime = ref('')
const updateDateTime = () => {
  currentDateTime.value = formatMonthDayTime(new Date(), { showSeconds: true })
}

// 服务状态
const serviceStatus = reactive({
  collector: 'healthy',
  flink: 'healthy',
  api: 'healthy'
})

const systemStatusType = computed(() => {
  const statuses = [serviceStatus.collector, serviceStatus.flink, serviceStatus.api]
  if (statuses.every(s => s === 'healthy')) return 'success'
  if (statuses.some(s => s === 'error')) return 'danger'
  return 'warning'
})

const systemStatusText = computed(() => {
  if (systemStatusType.value === 'success') return '正常运行'
  if (systemStatusType.value === 'danger') return '服务异常'
  return '部分降级'
})

// 图表数据
const symbols = ref(['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'])
const selectedSymbol = ref('BTC-USDT')
const priceInterval = ref('1m') // 默认1分钟，短时间也能显示数据
const latestAlerts = ref([])
const unreadAlertCount = ref(0)
const klineData = ref([])

// 格式化K线时间显示
const formatKlineTime = (timestamp) => {
  const date = parseDateTime(timestamp)
  if (!date) return ''
  if (priceInterval.value === '1d') {
    return date.toLocaleDateString('zh-CN', { month: '2-digit', day: '2-digit' })
  } else if (priceInterval.value === '1h') {
    return formatMonthDayTime(date, { showSeconds: false })
  } else {
    return formatTimeOnly(date, { showSeconds: false })
  }
}

// 价格图表配置
const priceChartOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    formatter: (params) => {
      const point = params[0]
      const timeStr = formatDateTime(klineData.value[point.dataIndex]?.timestamp, {
        showDate: true,
        showSeconds: false
      })
      return `${timeStr}<br/>价格: $${parseFloat(point.value).toLocaleString()}`
    }
  },
  xAxis: {
    type: 'category',
    data: klineData.value.map(k => formatKlineTime(k.timestamp)),
    boundaryGap: false,
    axisLabel: {
      rotate: priceInterval.value === '1h' ? 30 : 0,
      fontSize: 11
    }
  },
  yAxis: {
    type: 'value',
    scale: true,
    axisLabel: {
      formatter: '${value}'
    }
  },
  series: [{
    name: '价格',
    type: 'line',
    data: klineData.value.map(k => k.close),
    smooth: true,
    lineStyle: {
      width: 2,
      color: '#1890ff'
    },
    areaStyle: {
      color: {
        type: 'linear',
        x: 0,
        y: 0,
        x2: 0,
        y2: 1,
        colorStops: [
          { offset: 0, color: 'rgba(24, 144, 255, 0.3)' },
          { offset: 1, color: 'rgba(24, 144, 255, 0.05)' }
        ]
      }
    }
  }],
  grid: {
    left: '3%',
    right: '4%',
    bottom: '3%',
    containLabel: true
  }
}))

const formatDqTime = (ts) => {
  return formatTimeOnly(ts, { showSeconds: false, fallback: '' })
}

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
    data: dqTrend.value.map(item => formatDqTime(item.ts)),
    boundaryGap: false,
    axisLabel: { fontSize: 10 }
  },
  yAxis: {
    type: 'value',
    min: 0,
    max: 1,
    axisLabel: {
      formatter: (val) => `${Math.round(val * 100)}%`
    }
  },
  grid: {
    left: '4%',
    right: '4%',
    bottom: '6%',
    top: '10%',
    containLabel: true
  },
  series: [{
    name: 'DQ评分',
    type: 'line',
    data: dqTrend.value.map(item => Number(item.avg_score || item.avgScore || 0)),
    smooth: true,
    symbol: 'none',
    lineStyle: {
      width: 2,
      color: '#10b981'
    },
    areaStyle: {
      color: {
        type: 'linear',
        x: 0,
        y: 0,
        x2: 0,
        y2: 1,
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
    data: sourceTrend.value.map(item => formatDqTime(item.ts)),
    boundaryGap: false,
    axisLabel: { fontSize: 10 }
  },
  yAxis: {
    type: 'value',
    min: 0,
    max: 1,
    axisLabel: {
      formatter: (val) => `${Math.round(val * 100)}%`
    }
  },
  grid: {
    left: '4%',
    right: '4%',
    bottom: '6%',
    top: '10%',
    containLabel: true
  },
  series: [{
    name: '源覆盖率',
    type: 'line',
    data: sourceTrend.value.map(item => Number(item.global_coverage || item.globalCoverage || 0)),
    smooth: true,
    symbol: 'none',
    lineStyle: {
      width: 2,
      color: '#2563eb'
    },
    areaStyle: {
      color: {
        type: 'linear',
        x: 0,
        y: 0,
        x2: 0,
        y2: 1,
        colorStops: [
          { offset: 0, color: 'rgba(37, 99, 235, 0.35)' },
          { offset: 1, color: 'rgba(37, 99, 235, 0.05)' }
        ]
      }
    }
  }]
}))


// 加载市场数据（仅后端数据源）
const loadMarketData = async () => {
  const startTime = Date.now()
  try {
    let dataList = []
    
    // 首先尝试从后端获取
    try {
      const res = await getMarketDataV2()
      if (Array.isArray(res)) {
        dataList = res
      } else if (res && Array.isArray(res.data)) {
        dataList = res.data
      }
    } catch (e) {
      console.warn('后端市场数据获取失败:', e.message)
    }
    
    const hasValidPrice = dataList.some(item => parseFloat(item.price || item.lastPrice || 0) > 0)
    if (!hasValidPrice) {
      console.warn('后端暂未返回有效市场价格')
    }
    
    const latency = Date.now() - startTime
    coreData.dataLatency = latency
    
    // 统一符号格式处理函数
    const normalizeSymbol = (s) => {
      if (!s) return ''
      s = s.toUpperCase()
      if (s.includes('-')) return s
      if (s.endsWith('USDT')) return s.replace('USDT', '-USDT')
      return s
    }
    
    if (dataList.length > 0) {
      dataList.forEach(item => {
        const symbol = normalizeSymbol(item.symbol)
        const price = parseFloat(item.price || item.lastPrice || 0)
        const change = parseFloat(item.change24h || item.changePercent24h || 0)
        const volume = parseFloat(item.volume24h || item.volume || 0)
        
        if (symbol === 'BTC-USDT') {
          coreData.btcPrice = price > 0 ? price : coreData.btcPrice
          coreData.btcChange = change !== 0 ? change : coreData.btcChange
          coreData.btcVolume = volume > 0 ? volume : coreData.btcVolume
        } else if (symbol === 'ETH-USDT') {
          coreData.ethPrice = price > 0 ? price : coreData.ethPrice
          coreData.ethChange = change !== 0 ? change : coreData.ethChange
          coreData.ethVolume = volume > 0 ? volume : coreData.ethVolume
        }
      })
      serviceStatus.api = latency < 2000 ? 'healthy' : 'warning'
    } else {
      console.warn('市场数据为空')
      serviceStatus.api = 'warning'
    }
  } catch (error) {
    console.error('加载市场数据失败:', error)
    serviceStatus.api = 'error'
    coreData.dataLatency = 0
  }
}

// 改变价格走势时间周期
const changePriceInterval = (interval) => {
  priceInterval.value = interval
  loadKlineData()
}

const loadUserSymbols = async () => {
  try {
    const res = await getUserSymbolPreferences()
    const selected = Array.isArray(res?.selectedSymbols) ? res.selectedSymbols.filter(Boolean) : []
    if (selected.length === 0) {
      return
    }
    symbols.value = selected
    if (!symbols.value.includes(selectedSymbol.value)) {
      selectedSymbol.value = symbols.value[0]
    }
  } catch (error) {
    console.warn('加载用户交易对偏好失败，使用默认交易对:', error)
  }
}

// 加载K线数据（仅后端数据源）
const loadKlineData = async () => {
  try {
    let klineList = []
    
    // 首先尝试从后端获取
    try {
      const res = await getMarketKlineV2(selectedSymbol.value, priceInterval.value, 'fused', 100)
      if (res) {
        if (Array.isArray(res)) {
          klineList = res
        } else if (res.data) {
          if (Array.isArray(res.data)) {
            klineList = res.data
          } else if (res.data.data && Array.isArray(res.data.data)) {
            klineList = res.data.data
          }
        } else if (res.records && Array.isArray(res.records)) {
          klineList = res.records
        }
      }
    } catch (e) {
      console.warn('后端K线数据获取失败:', e.message)
    }
    
    if (klineList.length === 0) {
      console.warn(`${selectedSymbol.value} 后端暂无K线数据`)
    }
    
    if (klineList.length > 0) {
      // 转换数据格式并按时间排序
      klineData.value = klineList
        .filter(item => item && (item.openTime || item.timestamp))
        .map(item => ({
          timestamp: item.openTime || item.timestamp,
          open: parseFloat(item.open || item.openPrice || 0),
          high: parseFloat(item.high || item.highPrice || 0),
          low: parseFloat(item.low || item.lowPrice || 0),
          close: parseFloat(item.close || item.closePrice || item.price || 0),
          volume: parseFloat(item.volume || item.vol || 0)
        }))
        .filter(item => item.close > 0)
        .sort((a, b) => {
          const ta = parseDateTime(a.timestamp)?.getTime() || 0
          const tb = parseDateTime(b.timestamp)?.getTime() || 0
          return ta - tb
        })
    } else {
      console.warn(`${selectedSymbol.value} 暂无K线数据`)
      if (klineData.value.length === 0) {
        klineData.value = []
      }
    }
  } catch (error) {
    console.error('加载K线数据失败:', error)
    if (klineData.value.length === 0) {
      klineData.value = []
    }
  }
}

// 加载预警数据
const loadAlerts = async () => {
  try {
    const res = await getAlerts({ current: 1, size: 10, orderBy: 'trigger_time', orderDirection: 'desc' })
    
    // 处理不同的响应格式
    let records = []
    let total = 0
    
    if (res) {
      if (Array.isArray(res)) {
        records = res
        total = res.length
      } else if (res.records) {
        records = res.records
        total = res.total || records.length
      } else if (res.data) {
        if (Array.isArray(res.data)) {
          records = res.data
          total = res.data.length
        } else if (res.data.records) {
          records = res.data.records
          total = res.data.total || records.length
        }
      }
    }
    
    if (records.length > 0) {
      latestAlerts.value = records.slice(0, 10)
      unreadAlertCount.value = records.filter(a => !a.isRead && a.isRead !== 1).length
      
      // 统计预警数量
      coreData.activeAlerts = total
      coreData.criticalAlerts = records.filter(a => a.severity === 'CRITICAL').length
      coreData.highAlerts = records.filter(a => a.severity === 'HIGH').length
      coreData.newAlerts = unreadAlertCount.value
      
      if (records[0] && records[0].triggerTime) {
        coreData.latestAlertTime = parseDateTime(records[0].triggerTime) || new Date()
      }
    } else {
      latestAlerts.value = []
      coreData.activeAlerts = 0
      coreData.criticalAlerts = 0
      coreData.highAlerts = 0
      coreData.newAlerts = 0
      unreadAlertCount.value = 0
    }
  } catch (error) {
    console.error('加载预警数据失败:', error)
    latestAlerts.value = []
    coreData.activeAlerts = 0
    coreData.criticalAlerts = 0
    coreData.highAlerts = 0
    coreData.newAlerts = 0
    unreadAlertCount.value = 0
  }
}

// 更新数据流统计 - 从后端获取真实数据
const updateDataFlowStats = async () => {
  try {
    const { getDataFlowOverview } = await import('@/api/market')
    const overview = await getDataFlowOverview()
    
    if (overview) {
      // 更新Kafka数据 - Kafka接收的就是OKX的数据
      if (overview.kafka) {
        const kafkaData = overview.kafka
        const received = parseInt(kafkaData.messagesReceived) || 0
        const rps = parseFloat(kafkaData.messagesPerSecond) || 0
        const lag = parseInt(kafkaData.consumerLag) || parseInt(kafkaData.lag) || 0
        
        // OKX -> Kafka: 显示已接收的消息数
        dataFlow.okxReceived = received
        // Kafka队列: 显示消费者延迟
        dataFlow.kafkaBuffered = lag > 0 ? lag : received
        // 吞吐量
        dataFlow.throughput = rps
        
        const kafkaStatus = kafkaData.status || 'STARTING'
        serviceStatus.collector = (kafkaStatus === 'RUNNING' || kafkaStatus === 'running') ? 'healthy' : 'warning'
      } else {
        serviceStatus.collector = 'warning'
      }
      
      // 更新Flink数据
      if (overview.flink) {
        const flinkData = overview.flink
        let flinkJob = null
        if (Array.isArray(flinkData)) {
          flinkJob = flinkData.length > 0 ? flinkData[0] : null
        } else if (flinkData.jobs && Array.isArray(flinkData.jobs)) {
          flinkJob = flinkData.jobs.length > 0 ? flinkData.jobs[0] : null
        } else {
          flinkJob = flinkData
        }
        
        if (flinkJob) {
          const processed = parseInt(flinkJob.recordsProcessed) || parseInt(flinkJob.totalProcessed) || 0
          
          dataFlow.flinkProcessed = processed
          dataFlow.totalProcessed = dataFlow.flinkProcessed
          
          const status = flinkJob.status || 'STARTING'
          serviceStatus.flink = (status === 'RUNNING' || status === 'running') ? 'healthy' : 'warning'
        } else {
          serviceStatus.flink = 'warning'
        }
      } else {
        serviceStatus.flink = 'warning'
      }
      
      // 更新ClickHouse数据（仅真实值）
      if (overview.clickhouse) {
        const stored = parseInt(overview.clickhouse.recordsWritten) || 
                      parseInt(overview.clickhouse.totalWrites) || 0
        dataFlow.clickhouseStored = stored
      } else {
        dataFlow.clickhouseStored = 0
      }
    } else {
      // API返回空数据，但不改变已有数据
      serviceStatus.collector = 'warning'
      serviceStatus.flink = 'warning'
    }
    
    // 从预警数据获取告警统计
    try {
      const alertRes = await getAlerts({ current: 1, size: 10 })
      if (alertRes) {
        dataFlow.alertsGenerated = alertRes.total || (alertRes.records && alertRes.records.length) || 0
      }
    } catch (alertError) {
      console.warn('获取预警统计失败:', alertError)
    }

    // 获取DQ指标
    try {
      const dq = await getDqV2()
      if (dq) {
        dqStats.avgScore = Number(dq.avgScore || 0)
        dqStats.missingRate = Number(dq.missingRate || 0)
        dqStats.outlierRate = Number(dq.outlierRate || 0)
        dqStats.coverage = dq.coverage !== undefined ? Number(dq.coverage) : (1 - dqStats.missingRate)
      }
    } catch (dqError) {
      console.warn('获取DQ指标失败:', dqError)
    }

    // 获取多源覆盖率健康指标
    try {
      const health = await getSourceHealthV2()
      if (health) {
        sourceHealth.globalCoverage = Number(health.globalCoverage || 0)
        sourceHealth.degradedSymbols = Number(health.degradedSymbols || 0)
        sourceHealth.healthySymbols = Number(health.healthySymbols || 0)
        sourceHealth.activeSymbols = Number(health.activeSymbols || 0)
        sourceHealth.expectedSources = Number(health.expectedSources || 3)
        sourceHealth.status = health.status || 'STARTING'

        if (sourceHealth.degradedSymbols > 0 && serviceStatus.collector === 'healthy') {
          serviceStatus.collector = 'warning'
        }
      }
    } catch (sourceError) {
      console.warn('获取多源健康指标失败:', sourceError)
    }
  } catch (error) {
    console.error('获取数据流统计失败:', error)
    // 数据获取失败时，设置警告状态，但不重置数据
    serviceStatus.collector = 'warning'
    serviceStatus.flink = 'warning'
  }
}

const loadDqTrend = async () => {
  try {
    const res = await getDqTrendV2(60)
    const rows = Array.isArray(res) ? res : (res?.data || [])
    if (rows.length > 0) {
      const normalized = rows.map(row => ({
        ts: row.ts || row.timestamp || row.time,
        avgScore: row.avg_score ?? row.avgScore ?? 0
      }))
      dqTrend.value = normalized.reverse()
    }
  } catch (error) {
    console.warn('获取DQ趋势失败:', error)
  }
}

const loadSourceTrend = async () => {
  try {
    const res = await getSourceTrendV2(60)
    const rows = Array.isArray(res) ? res : (res?.data || [])
    if (rows.length > 0) {
      const normalized = rows.map(row => ({
        ts: row.ts || row.timestamp || row.time,
        global_coverage: row.global_coverage ?? row.globalCoverage ?? 0
      }))
      sourceTrend.value = normalized.reverse()
    }
  } catch (error) {
    console.warn('获取源覆盖率趋势失败:', error)
  }
}

// 工具函数
const formatPrice = (price) => {
  if (!price) return '0.00'
  return Number(price).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

const formatNumber = (num) => {
  if (!num) return '0'
  // 确保显示整数，吞吐量等数据不应有小数
  return Math.round(Number(num)).toLocaleString('en-US')
}

const formatTimeAgo = (time) => {
  if (!time) return '-'
  const parsed = parseDateTime(time)
  if (!parsed) return '-'
  const now = new Date()
  const diff = now - parsed
  if (diff < 0) return '刚刚'
  const minutes = Math.floor(diff / 60000)
  if (minutes < 1) return '刚刚'
  if (minutes < 60) return `${minutes}分钟前`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours}小时前`
  const days = Math.floor(hours / 24)
  return `${days}天前`
}

// 获取服务状态文本
const getStatusText = (status) => {
  const texts = {
    'healthy': '正常',
    'warning': '警告',
    'error': '异常'
  }
  return texts[status] || status
}

const getAlertRowClass = ({ row }) => {
  return !row.isRead ? 'unread-row' : ''
}

const getAlertTypeName = (type) => {
  const types = {
    'PRICE_SPIKE': '价格暴涨',
    'PRICE_DROP': '价格暴跌',
    'VOLUME_ANOMALY': '交易量异常',
    'WHALE_TRADE': '巨鲸交易'
  }
  return types[type] || type
}

const getAlertTypeTag = (type) => {
  const tags = {
    'PRICE_SPIKE': 'danger',
    'PRICE_DROP': 'warning',
    'VOLUME_ANOMALY': 'success',
    'WHALE_TRADE': 'info'
  }
  return tags[type] || ''
}

const getSeverityName = (severity) => {
  const names = {
    'CRITICAL': '严重',
    'HIGH': '高',
    'MEDIUM': '中',
    'LOW': '低'
  }
  return names[severity] || severity
}

const getSeverityType = (severity) => {
  const types = {
    'CRITICAL': 'danger',
    'HIGH': 'warning',
    'MEDIUM': 'info',
    'LOW': 'success'
  }
  return types[severity] || ''
}

// 生命周期
let refreshTimer = null

let dataFlowTimer = null
let dateTimeTimer = null
let dqTimer = null

onMounted(() => {
  loadMarketData()
  loadUserSymbols().finally(() => {
    loadKlineData()
  })
  loadAlerts()
  updateDataFlowStats()
  loadDqTrend()
  loadSourceTrend()
  updateDateTime()
  
  // 时间每秒刷新
  dateTimeTimer = setInterval(updateDateTime, 1000)
  
  // 数据流统计高频刷新 - 2秒一次，体现实时性
  dataFlowTimer = setInterval(() => {
    updateDataFlowStats()
  }, 2000)

  // DQ趋势低频刷新 - 30秒一次
  dqTimer = setInterval(() => {
    loadDqTrend()
    loadSourceTrend()
  }, 30000)
  
  // 其他数据较低频刷新 - 5秒一次
  refreshTimer = setInterval(() => {
    loadMarketData()
    loadKlineData()
    loadAlerts()
  }, 5000)
})

onUnmounted(() => {
  if (refreshTimer) {
    clearInterval(refreshTimer)
  }
  if (dataFlowTimer) {
    clearInterval(dataFlowTimer)
  }
  if (dateTimeTimer) {
    clearInterval(dateTimeTimer)
  }
  if (dqTimer) {
    clearInterval(dqTimer)
  }
})
</script>

<style scoped lang="scss">
.dashboard {
  padding: 16px;
  background: linear-gradient(135deg, #f8fafc 0%, #f1f5f9 100%);
  min-height: calc(100vh - 64px);
  
  // 顶部区域
  .top-section {
    margin-bottom: 12px;
  }
  
  // 迷你卡片 - 适中大小
  .mini-card {
    padding: 16px 18px;
    border-radius: 12px;
    background: white;
    box-shadow: 0 2px 8px rgba(0,0,0,0.06);
    transition: all 0.2s;
    height: 100%;
    
    &:hover {
      transform: translateY(-2px);
      box-shadow: 0 4px 12px rgba(0,0,0,0.1);
    }
    
    &.btc-card {
      border-left: 4px solid #f7931a;
      .crypto-icon { color: #f7931a; }
    }
    &.eth-card {
      border-left: 4px solid #627eea;
      .crypto-icon { color: #627eea; }
    }
    &.alert-card {
      border-left: 4px solid #ff4d4f;
      cursor: pointer;
    }
    &.system-card {
      border-left: 4px solid #13c2c2;
    }
    &.clickable:hover {
      background: #fff5f5;
    }
    
    .mini-header {
      display: flex;
      align-items: center;
      gap: 8px;
      margin-bottom: 8px;
      font-size: 13px;
      color: #64748b;
      font-weight: 500;
      
      .crypto-icon {
        font-size: 18px;
        font-weight: bold;
      }
    }
    
    .mini-price {
      font-size: 26px;
      font-weight: 700;
      color: #1e293b;
      margin-bottom: 6px;
      
      .currency {
        font-size: 16px;
        font-weight: 500;
        color: #64748b;
        margin-right: 2px;
      }
    }
    
    .mini-change {
      font-size: 14px;
      font-weight: 600;
      &.up { color: #10b981; }
      &.down { color: #ef4444; }
    }
    
    .mini-detail {
      font-size: 11px;
      display: flex;
      gap: 8px;
      .critical { color: #ef4444; }
      .high { color: #f97316; }
    }
    
    .mini-services {
      display: flex;
      gap: 6px;
      margin-top: 6px;
      
      span {
        width: 8px;
        height: 8px;
        border-radius: 50%;
        cursor: pointer;
        
        &.dot-healthy { background: #10b981; }
        &.dot-warning { background: #f59e0b; }
        &.dot-error { background: #ef4444; }
      }
    }
    
    .error-info {
      font-size: 10px;
      color: #ef4444;
      margin-top: 4px;
      font-weight: 500;
    }
  }
  
  // 实时统计
  .realtime-stats {
    background: linear-gradient(135deg, #1e3a5f 0%, #0f172a 100%);
    border-radius: 12px;
    padding: 14px 18px;
    color: white;
    height: 100%;
    
    .stats-header {
      display: flex;
      align-items: center;
      gap: 8px;
      margin-bottom: 12px;
      font-size: 13px;
      
      .live-dot {
        width: 8px;
        height: 8px;
        border-radius: 50%;
        background: #10b981;
        animation: pulse 1.5s infinite;
      }
      
      .update-time {
        margin-left: auto;
        font-size: 11px;
        opacity: 0.7;
      }
    }
    
    .stats-row {
      display: flex;
      justify-content: space-between;
      
      .stat-item {
        text-align: center;
        
        .stat-label {
          display: block;
          font-size: 11px;
          opacity: 0.7;
          margin-bottom: 4px;
        }
        
        .stat-value {
          font-size: 20px;
          font-weight: 700;
          
          &.highlight { color: #60a5fa; }
          &.warning { color: #f59e0b; }
          
          small {
            font-size: 12px;
            opacity: 0.7;
          }
        }
      }
    }
  }
  
  // 数据管道
  .data-pipeline {
    display: flex;
    align-items: center;
    justify-content: center;
    background: white;
    border-radius: 12px;
    padding: 16px 24px;
    margin-bottom: 16px;
    box-shadow: 0 2px 8px rgba(0,0,0,0.06);
    flex-wrap: wrap;
    gap: 8px;
    
    .pipeline-stage {
      display: flex;
      align-items: center;
      gap: 8px;
      
      .stage-icon {
        width: 40px;
        height: 40px;
        border-radius: 10px;
        display: flex;
        align-items: center;
        justify-content: center;
        color: white;
        font-size: 18px;
        
        &.okx { background: linear-gradient(135deg, #1890ff, #096dd9); }
        &.kafka { background: linear-gradient(135deg, #52c41a, #389e0d); }
        &.flink { background: linear-gradient(135deg, #722ed1, #531dab); }
        &.clickhouse { background: linear-gradient(135deg, #faad14, #d48806); }
        &.alert { background: linear-gradient(135deg, #f5222d, #cf1322); }
      }
      
      .stage-text {
        .name {
          display: block;
          font-size: 11px;
          color: #64748b;
        }
        .value {
          font-size: 16px;
          font-weight: 700;
          color: #1e293b;
          
          &.alert-num { color: #f5222d; }
        }
      }
    }
    
    .pipeline-arrow {
      margin: 0 4px;
    }
  }

  .dq-section {
    margin-bottom: 16px;
  }

  .dq-panel {
    background: white;
    border-radius: 12px;
    padding: 14px 18px;
    box-shadow: 0 2px 8px rgba(0,0,0,0.06);

    .dq-header {
      display: flex;
      justify-content: space-between;
      align-items: center;
      margin-bottom: 10px;

      .title {
        font-size: 14px;
        font-weight: 600;
        color: #1e293b;
      }
    }

    .dq-grid {
      display: grid;
      grid-template-columns: repeat(6, 1fr);
      gap: 12px;

      .dq-item {
        background: #f8fafc;
        border-radius: 10px;
        padding: 10px 12px;
        text-align: center;

        .label {
          font-size: 11px;
          color: #64748b;
          margin-bottom: 6px;
        }

        .value {
          font-size: 16px;
          font-weight: 700;
          color: #0f172a;

          &.warning { color: #f59e0b; }
          &.danger { color: #ef4444; }
        }
      }
    }

    .dq-chart {
      margin-top: 8px;
    }

    .source-trend {
      margin-top: 4px;

      .trend-title {
        font-size: 12px;
        color: #475569;
        margin: 4px 0 2px;
      }
    }
  }

  @media (max-width: 768px) {
    .dq-panel .dq-grid {
      grid-template-columns: repeat(2, 1fr);
    }
  }

  @media (min-width: 769px) and (max-width: 1200px) {
    .dq-panel .dq-grid {
      grid-template-columns: repeat(3, 1fr);
    }
  }
  
  @keyframes pulse {
    0%, 100% { opacity: 1; }
    50% { opacity: 0.4; }
  }
  
  // 卡片头部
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
    
    .flow-stats {
      display: flex;
      gap: 20px;
      font-size: 14px;
      
      .highlight {
        color: #1890ff;
      }
    }
  }
  
  @keyframes blink {
    0%, 100% { opacity: 1; }
    50% { opacity: 0.5; }
  }
  
  .pulse-badge {
    animation: pulse-badge 1.5s infinite;
  }
  
  @keyframes pulse-badge {
    0%, 100% { transform: scale(1); }
    50% { transform: scale(1.1); }
  }
  
  :deep(.unread-row) {
    background-color: #e6f7ff !important;
    font-weight: 500;
  }
}
</style>

