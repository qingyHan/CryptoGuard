<template>
  <div class="market-view">
    <!-- 实时状态栏 -->
    <div class="realtime-status-bar">
      <div class="status-left">
        <span
          class="live-indicator"
          :class="{ active: isLive }"
        >
          <span class="live-dot" />
          {{ isLive ? 'LIVE' : 'OFFLINE' }}
        </span>
        <span class="update-info">
          <el-icon><Clock /></el-icon>
          最后更新: {{ lastUpdateTime }}
        </span>
        <span class="refresh-countdown">
          {{ refreshPlan.label }}: {{ refreshCountdown }}s
        </span>
      </div>
      <div class="status-right">
        <el-button-group size="small">
          <el-button
            :type="autoRefresh ? 'primary' : 'default'"
            @click="toggleAutoRefresh"
          >
            <el-icon><VideoPlay v-if="!autoRefresh" /><VideoPause v-else /></el-icon>
            {{ autoRefresh ? '暂停' : '自动' }}
          </el-button>
          <el-button
            type="success"
            :loading="loading"
            @click="refreshData"
          >
            <el-icon><Refresh /></el-icon>
          </el-button>
        </el-button-group>
      </div>
    </div>

    <!-- 市场统计概览 -->
    <div class="market-summary">
      <div class="summary-item">
        <span class="summary-label">监控币种</span>
        <span class="summary-value">{{ marketData.length }}</span>
      </div>
      <div class="summary-item up">
        <span class="summary-label">上涨</span>
        <span class="summary-value">{{ upCount }}</span>
      </div>
      <div class="summary-item down">
        <span class="summary-label">下跌</span>
        <span class="summary-value">{{ downCount }}</span>
      </div>
      <div class="summary-item">
        <span class="summary-label">24H总成交量</span>
        <span class="summary-value">{{ formatVolume(totalVolume) }}</span>
      </div>
    </div>

    <el-card class="compare-card">
      <template #header>
        <div class="card-header">
          <div class="header-left">
            <span class="title">多源价格对比</span>
            <el-tag
              size="small"
              type="info"
            >
              Fused
            </el-tag>
          </div>
          <div class="header-right">
            <el-select
              v-model="compareSymbol"
              size="small"
              style="width: 160px"
            >
              <el-option
                v-for="s in compareSymbolOptions"
                :key="s"
                :label="s"
                :value="s"
              />
            </el-select>
            <el-button
              size="small"
              :loading="compareLoading"
              @click="loadCompareData"
            >
              刷新
            </el-button>
          </div>
        </div>
      </template>

      <div class="compare-metrics">
        <div class="metric">
          <div class="label">
            融合价
          </div>
          <div class="value">
            $ {{ formatPrice(compareStats.fusedPrice) }}
          </div>
        </div>
        <div class="metric">
          <div class="label">
            价差
          </div>
          <div class="value">
            {{ compareStats.spread.toFixed(4) }} ({{ compareStats.spreadPercent.toFixed(2) }}%)
          </div>
        </div>
        <div class="metric">
          <div class="label">
            置信度
          </div>
          <div class="value">
            {{ (compareStats.confidence * 100).toFixed(1) }}%
          </div>
        </div>
        <div class="metric">
          <div class="label">
            时间
          </div>
          <div class="value">
            {{ compareDisplayTimestamp }}
          </div>
        </div>
      </div>

      <el-table
        :data="compareRows"
        size="small"
        stripe
        style="width: 100%"
      >
        <el-table-column
          prop="source"
          label="来源"
          width="120"
        />
        <el-table-column
          prop="price"
          label="价格"
          align="right"
        >
          <template #default="{ row }">
            $ {{ formatPrice(row.price) }}
          </template>
        </el-table-column>
        <el-table-column
          prop="weight"
          label="权重"
          align="right"
        >
          <template #default="{ row }">
            {{ row.weight.toFixed(3) }}
          </template>
        </el-table-column>
        <el-table-column
          prop="diff"
          label="偏差"
          align="right"
        >
          <template #default="{ row }">
            {{ row.diff >= 0 ? '+' : '' }}{{ row.diff.toFixed(4) }}
          </template>
        </el-table-column>
        <el-table-column
          prop="diffPct"
          label="偏差%"
          align="right"
        >
          <template #default="{ row }">
            {{ row.diffPct >= 0 ? '+' : '' }}{{ row.diffPct.toFixed(2) }}%
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card class="market-card-container">
      <template #header>
        <div class="card-header">
          <div class="header-left">
            <span class="title">实时行情</span>
            <el-tag
              size="small"
              type="info"
            >
              {{ marketData.length }} 个交易对
            </el-tag>
          </div>
          <div class="header-right">
            <el-input
              v-model="searchKeyword"
              placeholder="搜索交易对"
              size="small"
              style="width: 150px"
              clearable
            >
              <template #prefix>
                <el-icon><Search /></el-icon>
              </template>
            </el-input>
            <el-select
              v-model="sortBy"
              size="small"
              style="width: 120px"
            >
              <el-option
                label="默认排序"
                value="default"
              />
              <el-option
                label="价格升序"
                value="price-asc"
              />
              <el-option
                label="价格降序"
                value="price-desc"
              />
              <el-option
                label="涨幅排序"
                value="change-desc"
              />
              <el-option
                label="跌幅排序"
                value="change-asc"
              />
            </el-select>
            <el-button
              size="small"
              @click="openPreferenceDialog"
            >
              <el-icon><Setting /></el-icon>
              自选交易对
            </el-button>
          </div>
        </div>
      </template>

      <!-- 市场概览 -->
      <MarketTickerGrid
        :items="filteredMarketData"
        :loading="initialLoading"
        :error="loadError"
        :visible-count="visibleCardCount"
        @retry="refreshData"
        @view-detail="viewDetail"
        @load-more="showMoreCards"
      />
    </el-card>

    <!-- K线图 -->
    <MarketKlineChart
      v-model:symbol="currentSymbol"
      v-model:interval="klineInterval"
      :symbol-options="marketData.map(i => i.symbol)"
      :loading="klineLoading"
      :chart-option="klineChartOption"
    />

    <el-dialog
      v-model="preferenceDialogVisible"
      title="自选交易对"
      width="520px"
    >
      <div class="preference-hint">
        仅显示你选择的交易对。你可以直接输入交易对，系统会自动校验映射与数据源后加入自选。最多可选 {{ maxSelectable }} 个。
      </div>
      <div class="custom-symbol-form">
        <el-select
          v-model="customSymbolQuote"
          style="width: 120px"
          clearable
          placeholder="计价"
        >
          <el-option
            v-for="item in quoteCurrencyOptions"
            :key="item.quoteCurrency"
            :label="item.quoteCurrency"
            :value="item.quoteCurrency"
          />
        </el-select>
        <el-input
          v-model="customSymbolInput"
          placeholder="输入 BTCUSDT / BTCUSDC / ETHBTC"
          @keyup.enter="addCustomSymbol"
        />
        <el-button
          type="primary"
          :loading="customSymbolAdding"
          @click="addCustomSymbol"
        >
          自动校验并添加
        </el-button>
      </div>
      <el-checkbox-group v-model="editingSelectedSymbols">
        <el-row :gutter="12">
          <el-col
            v-for="item in availableSymbolOptions"
            :key="item.symbol"
            :span="12"
          >
            <el-checkbox
              :label="item.symbol"
              :value="item.symbol"
            >
              {{ item.symbol }}
            </el-checkbox>
          </el-col>
        </el-row>
      </el-checkbox-group>
      <template #footer>
        <el-button @click="preferenceDialogVisible = false">
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="preferenceSaving"
          @click="savePreferenceSymbols"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onUnmounted, watch, computed } from 'vue'
// ECharts tree-shaken imports — only needed for klineChartOption construction
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { CandlestickChart, BarChart } from 'echarts/charts'
import {
  TitleComponent,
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
  TitleComponent,
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent
])
import { ElMessage } from 'element-plus'
import { useMarketStore } from '@/stores'
import { getMarketDataV2, getMarketKlineV2, getMarketPriceV2, getMarketSpreadV2 } from '@/api/market'
import { formatDateTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { formatPrice, formatVolume } from '@/utils/formatters'
import { clearPriceFlashFlags, mergeRealtimePriceUpdate } from '@/utils/marketRealtime'
import { resolveMarketRefreshPlan } from '@/utils/marketRefreshPolicy'
import {
  getConnectionStatus,
  offWebSocketEvent,
  onWebSocketEvent,
  subscribeToPriceUpdate,
  unsubscribeFromPriceUpdate
} from '@/utils/websocket'
import {
  getUserSymbolPreferences,
  updateUserSymbolPreferences,
  addCustomUserSymbolPreference,
  getUserSupportedQuoteCurrencies
} from '@/api/userPreference'
import { Clock, Refresh, VideoPlay, VideoPause, Search, Setting } from '@element-plus/icons-vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import MarketTickerGrid from '@/components/MarketTickerGrid.vue'
import MarketKlineChart from '@/components/MarketKlineChart.vue'
import TimeRangeSelector from '@/components/TimeRangeSelector.vue'

const marketStore = useMarketStore()
const PRICE_FLASH_RESET_MS = 1000

const marketData = ref([])
const fallbackSymbols = ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT']
const userSelectedSymbols = ref([...fallbackSymbols])
const availableSymbolOptions = ref(
  fallbackSymbols.map(symbol => ({ symbol, displayName: symbol, baseCurrency: '', quoteCurrency: '' }))
)
// Two-way bind to Pinia store for cross-view state sharing
const currentSymbol = computed({
  get: () => marketStore.selectedSymbol,
  set: (val) => marketStore.setSelectedSymbol(val)
})
const klineInterval = computed({
  get: () => marketStore.klineInterval,
  set: (val) => marketStore.setKlineInterval(val)
})
const loading = ref(false)
const initialLoading = ref(true)
const loadError = ref(false)
const autoRefresh = ref(true)
const isLive = ref(false)
const wsConnected = ref(getConnectionStatus())
const lastUpdateTime = ref('')
const refreshCountdown = ref(10)
const searchKeyword = ref('')
const sortBy = ref('default')
const visibleCardCount = ref(20) // virtual windowing: initial visible limit
const klineLoading = ref(false)
const compareSymbol = ref(fallbackSymbols[0])
const compareLoading = ref(false)
const compareRows = ref([])
const preferenceDialogVisible = ref(false)
const preferenceSaving = ref(false)
const editingSelectedSymbols = ref([...fallbackSymbols])
const maxSelectable = ref(20)
const customSymbolInput = ref('')
const customSymbolQuote = ref('USDT')
const customSymbolAdding = ref(false)
const quoteCurrencyOptions = ref([
  { quoteCurrency: 'USDT' }
])
const defaultQuoteCurrencies = ['USDT', 'USDC', 'BTC', 'ETH']
const compareStats = reactive({
  fusedPrice: 0,
  spread: 0,
  spreadPercent: 0,
  confidence: 0,
  timestamp: ''
})
let refreshTimer = null
let countdownTimer = null
let flashResetTimer = null
let previousPrices = {}
const subscribedSymbols = new Set()
const realtimeSubscriptionCount = ref(0)

const normalizeSymbol = (rawSymbol) => {
  if (!rawSymbol) return ''
  const upper = String(rawSymbol).trim().toUpperCase().replace('_', '-').replace('/', '-').replace(/\s+/g, '')
  if (upper.includes('-')) return upper
  const preferredQuote = String(customSymbolQuote.value || '').toUpperCase().trim()
  if (preferredQuote && upper.endsWith(preferredQuote) && upper.length > preferredQuote.length) {
    return `${upper.slice(0, -preferredQuote.length)}-${preferredQuote}`
  }
  const knownQuotes = Array.from(new Set([
    ...quoteCurrencyOptions.value.map(item => String(item?.quoteCurrency || '').toUpperCase().trim()).filter(Boolean),
    ...defaultQuoteCurrencies
  ])).sort((a, b) => b.length - a.length)
  for (const quote of knownQuotes) {
    if (upper.endsWith(quote) && upper.length > quote.length) {
      return `${upper.slice(0, -quote.length)}-${quote}`
    }
  }
  if (upper.endsWith('USDT')) return upper.replace('USDT', '-USDT')
  return upper
}

// 计算属性
const upCount = computed(() => marketData.value.filter(item => (item.change24h || 0) >= 0).length)
const downCount = computed(() => marketData.value.filter(item => (item.change24h || 0) < 0).length)
const totalVolume = computed(() => marketData.value.reduce((sum, item) => sum + (item.volume24h || 0), 0))
const upPercent = computed(() => {
  const total = marketData.value.length
  return total > 0 ? (upCount.value / total) * 100 : null
})
const downPercent = computed(() => {
  const total = marketData.value.length
  return total > 0 ? (downCount.value / total) * 100 : null
})

const filteredMarketData = computed(() => {
  let result = [...marketData.value]
  
  // 搜索过滤
  if (searchKeyword.value) {
    const keyword = searchKeyword.value.toUpperCase()
    result = result.filter(item => item.symbol.includes(keyword))
  }
  
  // 排序
  switch (sortBy.value) {
    case 'price-asc':
      result.sort((a, b) => (a.lastPrice || 0) - (b.lastPrice || 0))
      break
    case 'price-desc':
      result.sort((a, b) => (b.lastPrice || 0) - (a.lastPrice || 0))
      break
    case 'change-desc':
      result.sort((a, b) => (b.change24h || 0) - (a.change24h || 0))
      break
    case 'change-asc':
      result.sort((a, b) => (a.change24h || 0) - (b.change24h || 0))
      break
  }
  
  return result
})

// Virtual windowing: only render first N cards, reveal more on demand
const visibleMarketData = computed(() => filteredMarketData.value.slice(0, visibleCardCount.value))
const hasMoreCards = computed(() => filteredMarketData.value.length > visibleCardCount.value)
const showMoreCards = () => { visibleCardCount.value += 20 }

const compareSymbolOptions = computed(() => {
  const symbols = marketData.value.map(item => item.symbol).filter(Boolean)
  return symbols.length > 0 ? symbols : userSelectedSymbols.value
})

const compareDisplayTimestamp = computed(() =>
  formatDateTime(compareStats.timestamp, { showDate: true, showSeconds: true })
)

const refreshPlan = computed(() => resolveMarketRefreshPlan({
  websocketConnected: wsConnected.value,
  subscribedSymbolsCount: realtimeSubscriptionCount.value
}))

const klineChartOption = ref({
  title: {
    text: 'K线图',
    left: 'center'
  },
  tooltip: {
    trigger: 'axis',
    axisPointer: {
      type: 'cross'
    },
    backgroundColor: 'rgba(50, 50, 50, 0.9)',
    textStyle: { color: '#fff' },
    formatter: function(params) {
      let result = '<strong>' + params[0].axisValue + '</strong><br/>'
      params.forEach(param => {
        if (param.seriesName === 'K线' && param.data) {
          // 格式化价格函数：根据价格大小决定小数位数（仅 tooltip 使用）
          const fmtPrice = (price) => {
            if (price === null || price === undefined || isNaN(price)) return '-'
            const num = parseFloat(price)
            if (num >= 10000) return num.toLocaleString('en-US', { minimumFractionDigits: 1, maximumFractionDigits: 1 })
            if (num >= 100) return num.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
            if (num >= 1) return num.toLocaleString('en-US', { minimumFractionDigits: 4, maximumFractionDigits: 4 })
            return num.toLocaleString('en-US', { minimumFractionDigits: 6, maximumFractionDigits: 6 })
          }
          
          // ECharts candlestick tooltip的param.data格式: [index, open, close, low, high]
          // 第一个元素是数据索引，需要跳过
          const data = param.data
          const open = data[1]
          const close = data[2]
          const low = data[3]
          const high = data[4]
          result += `开: $${fmtPrice(open)}<br/>`
          result += `收: $${fmtPrice(close)}<br/>`
          result += `低: $${fmtPrice(low)}<br/>`
          result += `高: $${fmtPrice(high)}<br/>`
        } else if (param.seriesName === '成交量') {
          const vol = param.data?.value || param.data || 0
          // 格式化成交量，添加单位说明
          let volStr
          if (vol >= 1e9) {
            volStr = (vol / 1e9).toFixed(2) + ' B'  // 十亿
          } else if (vol >= 1e6) {
            volStr = (vol / 1e6).toFixed(2) + ' M'  // 百万
          } else if (vol >= 1e3) {
            volStr = (vol / 1e3).toFixed(2) + ' K'  // 千
          } else {
            volStr = vol.toFixed(4)  // 小数保留4位（加密货币交易量通常较小）
          }
          result += `成交量: ${volStr} 个<br/>`
        }
      })
      return result
    }
  },
  legend: {
    data: ['K线', '成交量'],
    top: 30
  },
  grid: [
    {
      left: '10%',
      right: '8%',
      top: '12%',
      height: '48%'
    },
    {
      left: '10%',
      right: '8%',
      top: '68%',
      height: '15%'
    }
  ],
  xAxis: [
    {
      type: 'category',
      data: [],
      scale: true,
      boundaryGap: true,
      axisLine: { onZero: false },
      splitLine: { show: false },
      axisLabel: { 
        show: true,  // 显示K线图的x轴标签
        fontSize: 10,
        interval: 'auto'
      }
    },
    {
      type: 'category',
      gridIndex: 1,
      data: [],
      scale: true,
      boundaryGap: true,
      axisLine: { onZero: false },
      axisLabel: { 
        show: false  // 隐藏成交量图的x轴标签，避免重复
      },
      splitLine: { show: false }
    }
  ],
  yAxis: [
    {
      scale: true,
      splitArea: { show: true }
    },
    {
      scale: true,
      gridIndex: 1,
      splitNumber: 3,
      name: '',  // 移除成交量名称，避免与x轴重叠
      nameLocation: 'end',
      nameTextStyle: {
        color: '#666',
        fontSize: 12
      },
      axisLabel: { 
        show: true,
        fontSize: 10,
        color: '#666',
        formatter: (value) => {
          if (value >= 1e9) return (value / 1e9).toFixed(1) + 'B'
          if (value >= 1e6) return (value / 1e6).toFixed(1) + 'M'
          if (value >= 1e3) return (value / 1e3).toFixed(1) + 'K'
          return value.toFixed(0)
        }
      },
      axisLine: { 
        show: true,
        lineStyle: { color: '#e0e0e0' }
      },
      axisTick: { 
        show: true,
        lineStyle: { color: '#e0e0e0' }
      },
      splitLine: { 
        show: true,
        lineStyle: { 
          type: 'dashed',
          color: '#f0f0f0'
        }
      }
    }
  ],
  dataZoom: [
    {
      type: 'inside',
      xAxisIndex: [0, 1],
      start: 60,
      end: 100
    },
    {
      show: true,
      xAxisIndex: [0, 1],
      type: 'slider',
      top: '88%',
      height: 20,
      start: 60,
      end: 100
    }
  ],
  series: [
    {
      name: 'K线',
      type: 'candlestick',
      data: [],
      itemStyle: {
        color: '#ef4444',
        color0: '#10b981',
        borderColor: '#ef4444',
        borderColor0: '#10b981'
      }
    },
    {
      name: '成交量',
      type: 'bar',
      xAxisIndex: 1,
      yAxisIndex: 1,
      data: []
    }
  ]
})

// formatPrice, formatVolume imported from @/utils/formatters

const updateLastUpdateTime = () => {
  lastUpdateTime.value = formatTimeOnly(new Date(), { showSeconds: true })
}

const getRefreshIntervalMs = () => (
  refreshPlan.value.intervalMs
)

const syncLiveState = () => {
  isLive.value = wsConnected.value && realtimeSubscriptionCount.value > 0
}

const scheduleFlashReset = () => {
  if (flashResetTimer) clearTimeout(flashResetTimer)
  flashResetTimer = setTimeout(() => {
    marketData.value = clearPriceFlashFlags(marketData.value)
  }, PRICE_FLASH_RESET_MS)
}

const startCountdown = (intervalMs = getRefreshIntervalMs()) => {
  refreshCountdown.value = Math.max(1, Math.ceil(intervalMs / 1000))
  if (countdownTimer) clearInterval(countdownTimer)
  countdownTimer = setInterval(() => {
    if (refreshCountdown.value > 0) {
      refreshCountdown.value--
    }
  }, 1000)
}

const toggleAutoRefresh = () => {
  autoRefresh.value = !autoRefresh.value
  if (autoRefresh.value) {
    startAutoRefresh()
  } else {
    stopAutoRefresh()
  }
}

const startAutoRefresh = () => {
  if (refreshTimer) clearInterval(refreshTimer)
  const plan = refreshPlan.value
  const intervalMs = plan.intervalMs
  syncLiveState()
  refreshTimer = setInterval(() => {
    refreshData({ silent: plan.mode === 'sync' })
    startCountdown(intervalMs)
  }, intervalMs)
  startCountdown(intervalMs)
}

const stopAutoRefresh = () => {
  if (refreshTimer) clearInterval(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
}

const unsubscribeRealtimePrices = () => {
  Array.from(subscribedSymbols).forEach(symbol => {
    unsubscribeFromPriceUpdate(symbol)
  })
  subscribedSymbols.clear()
  realtimeSubscriptionCount.value = 0
  syncLiveState()
}

const handleRealtimePriceUpdate = (payload) => {
  const result = mergeRealtimePriceUpdate(marketData.value, payload, previousPrices)
  if (!result.updated) {
    return
  }

  marketData.value = result.items
  previousPrices = result.previousPrices
  updateLastUpdateTime()
  syncLiveState()

  if (compareSymbol.value === result.payload?.symbol) {
    compareStats.fusedPrice = result.payload.price
    if (result.payload.timestamp) {
      compareStats.timestamp = result.payload.timestamp
    }
  }

  scheduleFlashReset()
}

const syncRealtimeSubscriptions = () => {
  if (!wsConnected.value) {
    unsubscribeRealtimePrices()
    return
  }

  const nextSymbols = new Set(userSelectedSymbols.value.map(normalizeSymbol).filter(Boolean))

  Array.from(subscribedSymbols).forEach(symbol => {
    if (!nextSymbols.has(symbol)) {
      unsubscribeFromPriceUpdate(symbol)
      subscribedSymbols.delete(symbol)
    }
  })

  nextSymbols.forEach(symbol => {
    if (!subscribedSymbols.has(symbol)) {
      const subscription = subscribeToPriceUpdate(symbol, handleRealtimePriceUpdate)
      if (subscription) {
        subscribedSymbols.add(symbol)
      }
    }
  })

  realtimeSubscriptionCount.value = subscribedSymbols.size
  syncLiveState()
}

const handleWebSocketConnect = () => {
  wsConnected.value = true
  syncRealtimeSubscriptions()
  if (autoRefresh.value) {
    startAutoRefresh()
  }
}

const handleWebSocketDisconnect = () => {
  wsConnected.value = false
  unsubscribeRealtimePrices()
  if (autoRefresh.value) {
    startAutoRefresh()
  }
}

const loadUserSymbolPreferences = async () => {
  try {
    const res = await getUserSymbolPreferences()
    maxSelectable.value = Number(res?.maxSelectable || 20)
    const selected = Array.isArray(res?.selectedSymbols)
      ? res.selectedSymbols.map(normalizeSymbol).filter(Boolean)
      : []
    const available = Array.isArray(res?.availableSymbols) ? res.availableSymbols : []

    if (available.length > 0) {
      availableSymbolOptions.value = available.map(item => ({
        symbol: normalizeSymbol(item.symbol),
        displayName: item.displayName || normalizeSymbol(item.symbol),
        baseCurrency: item.baseCurrency || '',
        quoteCurrency: item.quoteCurrency || ''
      })).filter(item => item.symbol)
    }

    if (selected.length > 0) {
      userSelectedSymbols.value = selected
    } else if (availableSymbolOptions.value.length > 0) {
      userSelectedSymbols.value = availableSymbolOptions.value.slice(0, 4).map(item => item.symbol)
    }

    if (!userSelectedSymbols.value.includes(currentSymbol.value)) {
      currentSymbol.value = userSelectedSymbols.value[0] || fallbackSymbols[0]
    }
    if (!userSelectedSymbols.value.includes(compareSymbol.value)) {
      compareSymbol.value = userSelectedSymbols.value[0] || fallbackSymbols[0]
    }
    syncRealtimeSubscriptions()
  } catch (error) {
    console.warn('加载用户交易对偏好失败，使用默认交易对:', error)
  }
}

const loadSupportedQuoteCurrencies = async () => {
  try {
    const res = await getUserSupportedQuoteCurrencies()
    if (Array.isArray(res) && res.length > 0) {
      quoteCurrencyOptions.value = res
      const normalizedQuote = String(customSymbolQuote.value || '').toUpperCase()
      if (!res.some(item => String(item.quoteCurrency).toUpperCase() === normalizedQuote)) {
        customSymbolQuote.value = res[0].quoteCurrency
      }
    }
  } catch (error) {
    console.warn('加载计价货币列表失败，使用默认计价货币列表')
    quoteCurrencyOptions.value = defaultQuoteCurrencies.map(quoteCurrency => ({ quoteCurrency }))
  }
}

const openPreferenceDialog = () => {
  editingSelectedSymbols.value = [...userSelectedSymbols.value]
  if (!customSymbolQuote.value) {
    customSymbolQuote.value = quoteCurrencyOptions.value[0]?.quoteCurrency || 'USDT'
  }
  preferenceDialogVisible.value = true
}

const addCustomSymbol = async () => {
  if (!customSymbolInput.value || !customSymbolInput.value.trim()) {
    ElMessage.warning('请输入交易对')
    return
  }
  if (editingSelectedSymbols.value.length >= maxSelectable.value) {
    ElMessage.warning(`最多可选择 ${maxSelectable.value} 个交易对`)
    return
  }
  customSymbolAdding.value = true
  try {
    const result = await addCustomUserSymbolPreference(
      customSymbolInput.value.trim(),
      customSymbolQuote.value || undefined
    )
    const selected = Array.isArray(result?.selectedSymbols)
      ? result.selectedSymbols.map(normalizeSymbol).filter(Boolean)
      : []
    if (result?.maxSelectable) {
      maxSelectable.value = Number(result.maxSelectable)
    }
    const addedSymbol = normalizeSymbol(result?.addedSymbol)
    if (addedSymbol && !availableSymbolOptions.value.some(item => item.symbol === addedSymbol)) {
      availableSymbolOptions.value = [
        ...availableSymbolOptions.value,
        {
          symbol: addedSymbol,
          displayName: addedSymbol,
          baseCurrency: addedSymbol.split('-')[0] || '',
          quoteCurrency: addedSymbol.split('-')[1] || ''
        }
      ]
    }
    if (selected.length > 0) {
      editingSelectedSymbols.value = selected
      userSelectedSymbols.value = selected
    }
    customSymbolInput.value = ''
    await loadUserSymbolPreferences()
    ElMessage.success(`已添加 ${result?.addedSymbol || '交易对'}`)
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || '交易对校验失败，请检查输入或联系管理员开放候选池')
  } finally {
    customSymbolAdding.value = false
  }
}

const savePreferenceSymbols = async () => {
  const normalized = Array.from(
    new Set(editingSelectedSymbols.value.map(normalizeSymbol).filter(Boolean))
  )
  if (normalized.length === 0) {
    ElMessage.warning('至少选择一个交易对')
    return
  }
  if (normalized.length > maxSelectable.value) {
    ElMessage.warning(`最多可选择 ${maxSelectable.value} 个交易对`)
    return
  }
  preferenceSaving.value = true
  try {
    await updateUserSymbolPreferences(normalized)
    userSelectedSymbols.value = normalized
    if (!userSelectedSymbols.value.includes(currentSymbol.value)) {
      currentSymbol.value = userSelectedSymbols.value[0]
    }
    if (!userSelectedSymbols.value.includes(compareSymbol.value)) {
      compareSymbol.value = userSelectedSymbols.value[0]
    }
    preferenceDialogVisible.value = false
    ElMessage.success('交易对偏好已保存')
    syncRealtimeSubscriptions()
    await refreshData()
    await fetchKlineData()
    await loadCompareData()
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || '保存失败')
  } finally {
    preferenceSaving.value = false
  }
}

const refreshData = async ({ silent = false } = {}) => {
  if (!silent) {
    loading.value = true
  }
  loadError.value = false
  try {
    let data = []
    
    // 首先尝试从后端获取
    try {
      const response = await getMarketDataV2()
      if (Array.isArray(response)) {
        data = response
      } else if (response && typeof response === 'object') {
        if (Array.isArray(response.data)) {
          data = response.data
        } else if (Array.isArray(response.records)) {
          data = response.records
        } else if (response.list && Array.isArray(response.list)) {
          data = response.list
        }
      }
    } catch (e) {
      console.warn('后端市场数据获取失败:', e.message)
    }

    const hasValidPrice = data.some(item => parseFloat(item.price || item.lastPrice || 0) > 0)
    if (!hasValidPrice) {
      console.warn('后端暂未返回有效市场价格，使用占位数据展示')
    }

    // 标准化所有数据的symbol并去重
    const symbolMap = new Map()
    data.forEach(item => {
      const normalized = normalizeSymbol(item.symbol)
      if (normalized && !symbolMap.has(normalized)) {
        symbolMap.set(normalized, { ...item, symbol: normalized })
      }
    })
    data = Array.from(symbolMap.values())

    // 如果数据为空或不足4个交易对，添加默认交易对
    const existingSymbols = data.map(item => item.symbol)
    
    for (const symbol of userSelectedSymbols.value) {
      if (!existingSymbols.includes(symbol)) {
        // 为缺失的交易对添加占位数据
        data.push({
          symbol: symbol,
          price: 0,
          lastPrice: 0,
          change24h: 0,
          volume24h: 0,
          high24h: 0,
          low24h: 0
        })
      }
    }

    const newData = data.map(item => {
      const prevPrice = previousPrices[item.symbol]
      let priceDirection = null
      let priceFlash = false

      // 使用 price 或 lastPrice（取决于API返回字段）
      const currentPrice = parseFloat(item.price || item.lastPrice || 0)

      if (prevPrice !== undefined && currentPrice !== prevPrice && currentPrice > 0) {
        priceDirection = currentPrice > prevPrice ? 'up' : 'down'
        priceFlash = true
      }

      if (currentPrice > 0) {
        previousPrices[item.symbol] = currentPrice
      }

      return {
        ...item,
        lastPrice: currentPrice,  // 确保使用 lastPrice 字段
        change24h: parseFloat(item.change24h || 0),
        volume24h: parseFloat(item.volume24h || item.volume || 0),
        high24h: item.high24h ? parseFloat(item.high24h) : null,
        low24h: item.low24h ? parseFloat(item.low24h) : null,
        priceDirection,
        priceFlash
      }
    })

    // 按用户配置顺序排序
    const sortOrder = userSelectedSymbols.value.reduce((acc, symbol, idx) => {
      acc[symbol] = idx + 1
      return acc
    }, {})
    newData.sort((a, b) => (sortOrder[a.symbol] || 99) - (sortOrder[b.symbol] || 99))

    marketData.value = newData
    updateLastUpdateTime()
    syncLiveState()

    scheduleFlashReset()

  } catch (error) {
    console.error('Failed to fetch market data:', error)
    loadError.value = error.message || '市场数据加载失败'
    syncLiveState()
  } finally {
    if (!silent) {
      loading.value = false
    }
  }
}

const loadCompareData = async () => {
  compareLoading.value = true
  try {
    const symbol = compareSymbol.value
    const [fusedResp, spreadResp] = await Promise.all([
      getMarketPriceV2(symbol, 'fused'),
      getMarketSpreadV2(symbol)
    ])

    const fusedPrice = Number(fusedResp?.price || 0)
    const sourcePrices = fusedResp?.sourcePrices || spreadResp?.sourcePrices || {}
    const sourceWeights = fusedResp?.sourceWeights || {}
    const confidence = Number(fusedResp?.confidence || 0)
    const spread = Number(spreadResp?.spread || 0)
    const spreadPercent = Number(spreadResp?.spreadPercent || 0)

    compareStats.fusedPrice = fusedPrice
    compareStats.spread = spread
    compareStats.spreadPercent = spreadPercent
    compareStats.confidence = confidence
    compareStats.timestamp = fusedResp?.timestamp || spreadResp?.timestamp || ''

    const sources = ['okx', 'binance', 'bybit']
    compareRows.value = sources.map(source => {
      const price = Number(sourcePrices?.[source] || 0)
      const weight = Number(sourceWeights?.[source] || 0)
      const diff = fusedPrice > 0 ? price - fusedPrice : 0
      const diffPct = fusedPrice > 0 ? (diff / fusedPrice) * 100 : 0
      return {
        source: source.toUpperCase(),
        price,
        weight,
        diff,
        diffPct
      }
    })
  } catch (error) {
    console.warn('多源对比数据获取失败:', error)
    compareRows.value = []
  } finally {
    compareLoading.value = false
  }
}

const fetchKlineData = async () => {
  klineLoading.value = true
  try {
    let klineList = []
    
    // 首先尝试从后端获取
    try {
      const response = await getMarketKlineV2(currentSymbol.value, klineInterval.value, 'fused', 100)
      if (response && response.data && Array.isArray(response.data)) {
        klineList = response.data
      } else if (Array.isArray(response)) {
        klineList = response
      }
    } catch (e) {
      console.warn('后端K线数据获取失败:', e.message)
    }
    
    if (klineList.length === 0) {
      console.warn(`${currentSymbol.value} 后端暂无K线数据`)
    }
    
    if (import.meta.env.DEV) console.log(`K线数据获取: ${currentSymbol.value}, 周期: ${klineInterval.value}, 数据量: ${klineList.length}`)
    
    if (klineList && klineList.length > 0) {
      // 按时间升序排列
      const sortedData = [...klineList].sort((a, b) => {
        const timeA = parseDateTime(a.openTime)?.getTime() || 0
        const timeB = parseDateTime(b.openTime)?.getTime() || 0
        return timeA - timeB
      })
      
      const times = sortedData.map(item => {
        const localDate = parseDateTime(item.openTime)
        if (!localDate) return ''
        
        // 根据时间周期选择显示格式（使用本地时间）
        if (klineInterval.value === '1d') {
          return localDate.toLocaleDateString('zh-CN', { month: '2-digit', day: '2-digit' })
        } else if (klineInterval.value === '1h' || klineInterval.value === '4h') {
          return formatDateTime(localDate, { showDate: true, showSeconds: false })
        } else {
          return formatTimeOnly(localDate, { showSeconds: false })
        }
      })
      
      // K 线数据格式: [open, close, low, high]
      const candlestickData = sortedData.map(item => [
        parseFloat(item.open),
        parseFloat(item.close),
        parseFloat(item.low),
        parseFloat(item.high)
      ])
      
      // 成交量数据，根据涨跌设置颜色
      const volumeData = sortedData.map(item => ({
        value: parseFloat(item.volume),
        itemStyle: {
          color: parseFloat(item.close) >= parseFloat(item.open) ? '#10b981' : '#ef4444'
        }
      }))

      klineChartOption.value.xAxis[0].data = times
      klineChartOption.value.xAxis[1].data = times
      klineChartOption.value.series[0].data = candlestickData
      klineChartOption.value.series[1].data = volumeData
      klineChartOption.value.title.text = `${currentSymbol.value} K线图`
      
      if (import.meta.env.DEV) console.log(`K线图更新成功: ${candlestickData.length}根K线`)
    } else {
      console.warn(`${currentSymbol.value} 暂无K线数据，等待Flink作业生成数据...`)
      // 显示空状态提示
      klineChartOption.value.xAxis[0].data = []
      klineChartOption.value.xAxis[1].data = []
      klineChartOption.value.series[0].data = []
      klineChartOption.value.series[1].data = []
      klineChartOption.value.title.text = `${currentSymbol.value} K线图 (等待数据中...)`
    }
  } catch (error) {
    console.error('Failed to fetch kline data:', error)
    // 显示错误状态
    klineChartOption.value.xAxis[0].data = []
    klineChartOption.value.xAxis[1].data = []
    klineChartOption.value.series[0].data = []
    klineChartOption.value.series[1].data = []
    klineChartOption.value.title.text = `${currentSymbol.value} K线图 (加载失败)`
  } finally {
    klineLoading.value = false
  }
}

const viewDetail = (symbol) => {
  currentSymbol.value = symbol
}

watch([currentSymbol, klineInterval], () => {
  fetchKlineData()
})

watch(compareSymbol, () => {
  loadCompareData()
})

watch(userSelectedSymbols, () => {
  syncRealtimeSubscriptions()
  if (autoRefresh.value) {
    startAutoRefresh()
  }
}, { deep: true })

onMounted(async () => {
  try {
    onWebSocketEvent('connect', handleWebSocketConnect)
    onWebSocketEvent('disconnect', handleWebSocketDisconnect)
    wsConnected.value = getConnectionStatus()
    await Promise.all([loadUserSymbolPreferences(), loadSupportedQuoteCurrencies()])
    await refreshData()
    fetchKlineData()
    loadCompareData()
    syncRealtimeSubscriptions()
    startAutoRefresh()
  } catch (e) {
    console.error('Market initial load failed:', e)
    loadError.value = e.message || '市场数据加载失败'
  } finally {
    initialLoading.value = false
  }
})

onUnmounted(() => {
  offWebSocketEvent('connect', handleWebSocketConnect)
  offWebSocketEvent('disconnect', handleWebSocketDisconnect)
  unsubscribeRealtimePrices()
  stopAutoRefresh()
  if (flashResetTimer) clearTimeout(flashResetTimer)
})
</script>

<style scoped>
.market-view {
  padding: 20px;
  background: linear-gradient(135deg, #f5f7fa 0%, #e4e8ec 100%);
  min-height: 100vh;
}

/* 实时状态栏 */
.realtime-status-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  background: linear-gradient(135deg, #eaf3fb 0%, #d6eaff 100%);
  color: #2d3a4a;
  padding: 14px 20px;
  border-radius: 8px;
  margin-bottom: 20px;
  box-shadow: 0 2px 8px rgba(111, 168, 220, 0.1);
}

.status-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 24px;
  min-width: 0;
}

.status-right {
  margin-left: auto;
}

.live-indicator {
  display: flex;
  align-items: center;
  gap: 6px;
  font-weight: bold;
  font-size: 13px;
  padding: 4px 12px;
  background: rgba(255, 255, 255, 0.5);
  border-radius: 20px;
  color: #888;
}

.live-indicator.active {
  color: #10b981;
}

.live-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #888;
}

.live-indicator.active .live-dot {
  background: #10b981;
  animation: pulse 1.5s infinite;
}

@keyframes pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.5; transform: scale(1.2); }
}

.update-info, .refresh-countdown {
  font-size: 14px;
  color: #4a5568;
  display: flex;
  align-items: center;
  gap: 4px;
}

.refresh-countdown {
  color: #e67e22;
  font-weight: 500;
}

/* 市场统计概览 - 浅色简洁样式 */
.market-summary {
  display: flex;
  gap: 20px;
  margin-bottom: 20px;
}

.summary-item {
  flex: 1;
  background: white;
  padding: 15px 20px;
  border-radius: 10px;
  text-align: center;
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.05);
  border-left: 3px solid #1890ff;
  transition: transform 0.2s, box-shadow 0.2s;
}

.summary-item:hover {
  transform: translateY(-2px);
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.08);
}

.summary-item.up {
  border-left-color: #10b981;
}

.summary-item.down {
  border-left-color: #ef4444;
}

.summary-label {
  display: block;
  font-size: 12px;
  color: #666;
  margin-bottom: 5px;
}

.summary-value {
  font-size: 20px;
  font-weight: bold;
  color: #333;
}

.summary-item.up .summary-value {
  color: #10b981;
}

.summary-item.down .summary-value {
  color: #ef4444;
}

/* 多源对比 */
.compare-card {
  margin-bottom: 20px;
  border-radius: 12px;
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.06);
}

.compare-metrics {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  margin-bottom: 12px;
}

.compare-metrics .metric {
  background: #f8fafc;
  border-radius: 10px;
  padding: 10px 12px;
  text-align: center;
}

.compare-metrics .label {
  font-size: 11px;
  color: #64748b;
  margin-bottom: 6px;
}

.compare-metrics .value {
  font-size: 16px;
  font-weight: 700;
  color: #0f172a;
}

.compare-metrics .metric:last-child .value {
  font-size: 13px;
  font-family: 'SF Mono', Monaco, monospace;
}

/* 卡片头部 */
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 10px;
}

.header-left .title {
  font-size: 16px;
  font-weight: bold;
}

.header-right {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.controls {
  display: flex;
  gap: 10px;
  align-items: center;
}

.market-card-container {
  border-radius: 12px;
  box-shadow: 0 4px 20px rgba(0, 0, 0, 0.08);
}

.market-overview {
  padding: 10px 0;
}

/* market-card styles now owned by MarketTickerGrid.vue */

.kline-card {
  margin-top: 20px;
  border-radius: 12px;
  box-shadow: 0 4px 20px rgba(0, 0, 0, 0.08);
}

.preference-hint {
  margin-bottom: 12px;
  color: #64748b;
  font-size: 13px;
  line-height: 1.5;
}

.custom-symbol-form {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
}

/* 响应式 */
@media (max-width: 768px) {
  .market-summary {
    flex-wrap: wrap;
    gap: 12px;
  }

  .summary-item {
    flex: 1 1 45%;
    min-width: 120px;
    padding: 12px 16px;
  }

  .summary-value {
    font-size: 18px;
  }

  .compare-metrics {
    grid-template-columns: repeat(2, 1fr);
  }
  
  .realtime-status-bar {
    flex-direction: column;
    gap: 10px;
  }
  
  .status-left {
    flex-wrap: wrap;
    justify-content: center;
  }

  .custom-symbol-form {
    flex-direction: column;
  }
}

@media (max-width: 1200px) {
  .status-left {
    gap: 12px;
  }

  .update-info,
  .refresh-countdown {
    font-size: 12px;
  }

  .header-right {
    gap: 8px;
  }
}
</style>
