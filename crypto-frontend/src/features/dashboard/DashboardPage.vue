<template>
  <div class="dashboard">
    <!-- 全局加载 / 错误提示 -->
    <LoadErrorPlaceholder
      :loading="initialLoading"
      :error="loadError"
      :rows="6"
      title="仪表盘加载失败"
      @retry="retryLoad"
    >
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
                  :content="'数据采集: ' + getStatusText(serviceStatus.kafka)"
                  placement="top"
                >
                  <span :class="'dot-' + serviceStatus.kafka" />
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
                <template v-if="serviceStatus.kafka !== 'healthy'">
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
    <DataPipelineBar
      :okx-received="dataFlow.okxReceived"
      :kafka-buffered="dataFlow.kafkaBuffered"
      :flink-processed="dataFlow.flinkProcessed"
      :clickhouse-stored="dataFlow.clickhouseStored"
      :alerts-generated="dataFlow.alertsGenerated"
    />

    <!-- 数据质量概览 -->
    <el-row
      :gutter="16"
      class="dq-section"
    >
      <el-col
        :xs="24"
        :lg="24"
      >
        <DataQualityPanel
          :stats="dqStats"
          :source-health="sourceHealth"
          :dq-trend="dqTrend"
          :source-trend="sourceTrend"
        />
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
                <SymbolSelector
                  v-model="selectedSymbol"
                  size="small"
                  width="150px"
                  style="margin-right: 10px"
                  @change="loadKlineData"
                  @symbols-loaded="onSymbolsLoaded"
                />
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
    </LoadErrorPlaceholder>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onUnmounted, computed, watch } from 'vue'
import { useAppStore, useMarketStore } from '@/stores'
import { getMarketDataV2, getMarketKlineV2, getDqV2, getDqTrendV2, getSourceHealthV2, getSourceTrendV2 } from '@/api/market'
import { getAlerts } from '@/api/alert'
import { formatDateTime, formatMonthDayTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { formatPrice, formatInteger as formatNumber, normalizeSymbol as normalizeSymbolUtil } from '@/utils/formatters'
import { resolveDashboardRefreshPlan } from '@/utils/dashboardRefreshPolicy'
import { BellFilled, Connection } from '@element-plus/icons-vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import DataPipelineBar from '@/components/DataPipelineBar.vue'
import DataQualityPanel from '@/components/DataQualityPanel.vue'
import { getConnectionStatus, subscribeToPriceUpdate, unsubscribeFromPriceUpdate } from '@/utils/websocket'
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

// 加载状态
const initialLoading = ref(true)
const loadError = ref('')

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

const activeFlinkStates = new Set([
  'RUNNING',
  'RESTARTING',
  'CREATED',
  'INITIALIZING',
  'DEPLOYING',
  'RECONCILING',
  'CANCELLING',
  'FAILING'
])

const pickPreferredFlinkJob = (jobs) => {
  if (!Array.isArray(jobs) || jobs.length === 0) {
    return null
  }
  return jobs.find(job => String(job?.status || '').toUpperCase() === 'RUNNING')
    || jobs.find(job => activeFlinkStates.has(String(job?.status || '').toUpperCase()))
    || jobs[0]
}

// 服务状态 — synced to Pinia
const serviceStatus = computed(() => appStore.serviceStatus)

const systemStatusType = computed(() => {
  const s = serviceStatus.value
  const statuses = [s.kafka, s.flink, s.api]
  if (statuses.every(v => v === 'healthy')) return 'success'
  if (statuses.some(v => v === 'error')) return 'danger'
  return 'warning'
})

const systemStatusText = computed(() => {
  if (systemStatusType.value === 'success') return '正常运行'
  if (systemStatusType.value === 'danger') return '服务异常'
  return '部分降级'
})

// 利用Pinia全局状态管理
const appStore = useAppStore()
const marketStore = useMarketStore()
const wsConnected = computed(() => appStore.wsConnected)
const realtimeSubscriptionCount = ref(0)
const priceSubscriptions = new Set()
const coreRealtimeSymbols = ['BTC-USDT', 'ETH-USDT']

// 图表数据（与Pinia联动）
const selectedSymbol = computed({
  get: () => marketStore.selectedSymbol,
  set: (val) => marketStore.setSelectedSymbol(val)
})
const priceInterval = ref('1m') // 默认1分钟，短时间也能显示数据
// Use Pinia store as single source of truth for alerts
const latestAlerts = computed(() => appStore.latestAlerts)
const unreadAlertCount = computed(() => appStore.unreadAlertCount)
const klineData = ref([])
const dashboardRefreshPlan = computed(() => resolveDashboardRefreshPlan({
  websocketConnected: wsConnected.value,
  priceSubscriptionsCount: realtimeSubscriptionCount.value
}))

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

// DQ趋势图表选项已移至 DataQualityPanel.vue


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
    
    // 使用共享的 normalizeSymbol 工具函数
    if (dataList.length > 0) {
      dataList.forEach(item => {
        const symbol = normalizeSymbolUtil(item.symbol)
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
      appStore.updateServiceStatus('api', latency < 2000 ? 'healthy' : 'warning')
    } else {
      console.warn('市场数据为空')
      appStore.updateServiceStatus('api', 'warning')
    }
  } catch (error) {
    console.error('加载市场数据失败:', error)
    appStore.updateServiceStatus('api', 'error')
    coreData.dataLatency = 0
  }
}

const applyRealtimeCorePrice = (payload) => {
  const symbol = normalizeSymbolUtil(payload?.symbol)
  const price = Number(payload?.price ?? payload?.lastPrice ?? 0)
  const change24h = Number(payload?.change24h ?? payload?.changePercent ?? 0)

  if (!symbol || !(price > 0)) {
    return
  }

  if (symbol === 'BTC-USDT') {
    coreData.btcPrice = price
    if (Number.isFinite(change24h)) {
      coreData.btcChange = change24h
    }
  } else if (symbol === 'ETH-USDT') {
    coreData.ethPrice = price
    if (Number.isFinite(change24h)) {
      coreData.ethChange = change24h
    }
  } else {
    return
  }

  coreData.dataLatency = 0
  appStore.updateServiceStatus('api', 'healthy')
}

const syncCoreRealtimeSubscriptions = () => {
  if (!wsConnected.value && !getConnectionStatus()) {
    Array.from(priceSubscriptions).forEach(symbol => {
      unsubscribeFromPriceUpdate(symbol)
    })
    priceSubscriptions.clear()
    realtimeSubscriptionCount.value = 0
    return
  }

  coreRealtimeSymbols.forEach(symbol => {
    if (!priceSubscriptions.has(symbol)) {
      const sub = subscribeToPriceUpdate(symbol, applyRealtimeCorePrice)
      if (sub) {
        priceSubscriptions.add(symbol)
      }
    }
  })

  realtimeSubscriptionCount.value = priceSubscriptions.size
}

// 改变价格走势时间周期
const changePriceInterval = (interval) => {
  priceInterval.value = interval
  loadKlineData()
}

const onSymbolsLoaded = (loadedSymbols) => {
  marketStore.symbols = loadedSymbols
  loadKlineData()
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
      // Sync alerts to Pinia store (single source of truth)
      records.slice(0, 10).forEach(a => appStore.addAlert(a))
      const unread = records.filter(a => !a.isRead && a.isRead !== 1).length
      appStore.setUnreadCount(unread)
      
      // 统计预警数量
      coreData.activeAlerts = total
      coreData.criticalAlerts = records.filter(a => a.severity === 'CRITICAL').length
      coreData.highAlerts = records.filter(a => a.severity === 'HIGH').length
      coreData.newAlerts = unread
      
      if (records[0] && records[0].triggerTime) {
        coreData.latestAlertTime = parseDateTime(records[0].triggerTime) || new Date()
      }
    } else {
      appStore.latestAlerts = []
      coreData.activeAlerts = 0
      coreData.criticalAlerts = 0
      coreData.highAlerts = 0
      coreData.newAlerts = 0
      appStore.setUnreadCount(0)
    }
  } catch (error) {
    console.error('加载预警数据失败:', error)
    appStore.latestAlerts = []
    coreData.activeAlerts = 0
    coreData.criticalAlerts = 0
    coreData.highAlerts = 0
    coreData.newAlerts = 0
    appStore.setUnreadCount(0)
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
        appStore.updateServiceStatus('kafka', (kafkaStatus === 'RUNNING' || kafkaStatus === 'running') ? 'healthy' : 'warning')
      } else {
        appStore.updateServiceStatus('kafka', 'warning')
      }
      
      // 更新Flink数据
      if (overview.flink) {
        const flinkData = overview.flink
        let flinkJob = null
        if (Array.isArray(flinkData)) {
          flinkJob = pickPreferredFlinkJob(flinkData)
        } else if (flinkData.jobs && Array.isArray(flinkData.jobs)) {
          flinkJob = pickPreferredFlinkJob(flinkData.jobs)
        } else {
          flinkJob = flinkData
        }
        
        if (flinkJob) {
          const processed = parseInt(flinkJob.recordsProcessed) || parseInt(flinkJob.totalProcessed) || 0
          
          dataFlow.flinkProcessed = processed
          dataFlow.totalProcessed = dataFlow.flinkProcessed
          
          const status = flinkJob.status || 'STARTING'
          appStore.updateServiceStatus('flink', (status === 'RUNNING' || status === 'running') ? 'healthy' : 'warning')
        } else {
          appStore.updateServiceStatus('flink', 'warning')
        }
      } else {
        appStore.updateServiceStatus('flink', 'warning')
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
      appStore.updateServiceStatus('kafka', 'warning')
      appStore.updateServiceStatus('flink', 'warning')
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

        if (sourceHealth.degradedSymbols > 0 && serviceStatus.value.kafka === 'healthy') {
          appStore.updateServiceStatus('kafka', 'warning')
        }
      }
    } catch (sourceError) {
      console.warn('获取多源健康指标失败:', sourceError)
    }
  } catch (error) {
    console.error('获取数据流统计失败:', error)
    // 数据获取失败时，设置警告状态，但不重置数据
    appStore.updateServiceStatus('kafka', 'warning')
    appStore.updateServiceStatus('flink', 'warning')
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

// 工具函数 (formatPrice, formatNumber 由 @/utils/formatters 提供)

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
  return tags[type] || 'info'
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
  return types[severity] || 'info'
}

// 重新加载（错误恢复）
const retryLoad = async () => {
  initialLoading.value = true
  loadError.value = ''
  try {
    await Promise.all([
      loadMarketData(),
      loadKlineData(),
      loadAlerts(),
      updateDataFlowStats(),
      loadDqTrend(),
      loadSourceTrend()
    ])
  } catch (e) {
    loadError.value = e.message || '数据加载失败'
  } finally {
    initialLoading.value = false
  }
}

// 生命周期
let marketRefreshTimer = null
let klineRefreshTimer = null
let alertRefreshTimer = null
let dataFlowTimer = null
let dateTimeTimer = null
let dqTimer = null

const startDashboardRefreshTimers = () => {
  if (marketRefreshTimer) clearInterval(marketRefreshTimer)
  if (klineRefreshTimer) clearInterval(klineRefreshTimer)
  if (alertRefreshTimer) clearInterval(alertRefreshTimer)

  const plan = dashboardRefreshPlan.value
  marketRefreshTimer = setInterval(() => {
    loadMarketData()
  }, plan.marketSyncMs)
  alertRefreshTimer = setInterval(() => {
    loadAlerts()
  }, plan.alertsSyncMs)
  klineRefreshTimer = setInterval(() => {
    loadKlineData()
  }, plan.klineSyncMs)
}

watch(wsConnected, () => {
  syncCoreRealtimeSubscriptions()
  startDashboardRefreshTimers()
})

onMounted(async () => {
  try {
    await Promise.all([
      loadMarketData(),
      loadKlineData(),
      loadAlerts(),
      updateDataFlowStats(),
      loadDqTrend(),
      loadSourceTrend()
    ])
  } catch (e) {
    loadError.value = e.message || '初始数据加载失败'
  } finally {
    initialLoading.value = false
  }
  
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

  syncCoreRealtimeSubscriptions()
  startDashboardRefreshTimers()
})

onUnmounted(() => {
  if (marketRefreshTimer) {
    clearInterval(marketRefreshTimer)
  }
  if (klineRefreshTimer) {
    clearInterval(klineRefreshTimer)
  }
  if (alertRefreshTimer) {
    clearInterval(alertRefreshTimer)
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
  Array.from(priceSubscriptions).forEach(symbol => {
    unsubscribeFromPriceUpdate(symbol)
  })
  priceSubscriptions.clear()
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
  
  // 数据管道和DQ面板样式已移至 DataPipelineBar.vue / DataQualityPanel.vue

  .dq-section {
    margin-bottom: 16px;
  }

  @media (max-width: 768px) {
    /* DataQualityPanel responsive handled in component */
  }

  @media (min-width: 769px) and (max-width: 1200px) {
    /* DataQualityPanel responsive handled in component */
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

