<template>
  <div class="dashboard">
    <!-- 核心实时数据指标 -->
    <el-row :gutter="20" class="core-metrics">
      <el-col :xs="24" :sm="12" :md="6">
        <el-card class="metric-card btc-card">
          <div class="metric-header">
            <span class="crypto-icon">₿</span>
            <span class="crypto-name">BTC/USDT</span>
          </div>
          <div class="metric-value">{{ formatPrice(coreData.btcPrice) }}</div>
          <div class="metric-change" :class="coreData.btcChange >= 0 ? 'up' : 'down'">
            <el-icon><component :is="coreData.btcChange >= 0 ? 'CaretTop' : 'CaretBottom'" /></el-icon>
            {{ Math.abs(coreData.btcChange).toFixed(2) }}%
          </div>
          <div class="metric-volume">24h量: {{ formatVolume(coreData.btcVolume) }}</div>
        </el-card>
      </el-col>

      <el-col :xs="24" :sm="12" :md="6">
        <el-card class="metric-card eth-card">
          <div class="metric-header">
            <span class="crypto-icon">Ξ</span>
            <span class="crypto-name">ETH/USDT</span>
          </div>
          <div class="metric-value">{{ formatPrice(coreData.ethPrice) }}</div>
          <div class="metric-change" :class="coreData.ethChange >= 0 ? 'up' : 'down'">
            <el-icon><component :is="coreData.ethChange >= 0 ? 'CaretTop' : 'CaretBottom'" /></el-icon>
            {{ Math.abs(coreData.ethChange).toFixed(2) }}%
          </div>
          <div class="metric-volume">24h量: {{ formatVolume(coreData.ethVolume) }}</div>
        </el-card>
      </el-col>

      <el-col :xs="24" :sm="12" :md="6">
        <el-card class="metric-card alert-card clickable" @click="$router.push('/alert')">
          <div class="metric-header">
            <el-icon class="metric-icon"><BellFilled /></el-icon>
            <span class="crypto-name">活跃预警</span>
          </div>
          <div class="metric-value alert-value">
            {{ coreData.activeAlerts }}
            <el-badge v-if="coreData.newAlerts > 0" :value="coreData.newAlerts" class="pulse-badge" />
          </div>
          <div class="metric-detail">
            <span class="critical-count">严重: {{ coreData.criticalAlerts }}</span>
            <span class="divider">|</span>
            <span class="high-count">高: {{ coreData.highAlerts }}</span>
          </div>
          <div class="metric-volume">最新: {{ formatTimeAgo(coreData.latestAlertTime) }}</div>
        </el-card>
      </el-col>

      <el-col :xs="24" :sm="12" :md="6">
        <el-card class="metric-card system-card">
          <div class="metric-header">
            <el-icon class="metric-icon"><Connection /></el-icon>
            <span class="crypto-name">系统状态</span>
          </div>
          <div class="metric-value">
            <el-tag :type="systemStatusType" effect="dark" size="large">
              {{ systemStatusText }}
            </el-tag>
          </div>
          <div class="metric-detail services">
            <span :class="'service-' + serviceStatus.collector">数据采集</span>
            <span :class="'service-' + serviceStatus.flink">Flink</span>
            <span :class="'service-' + serviceStatus.api">API</span>
          </div>
          <div class="metric-volume">数据延迟: {{ coreData.dataLatency }}ms</div>
        </el-card>
      </el-col>
    </el-row>

    <!-- 实时数据流可视化 -->
    <el-row :gutter="20" class="data-flow-row">
      <el-col :span="24">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>
                <span class="live-indicator"></span>
                实时数据流 - OKX WebSocket → Kafka → Flink → ClickHouse
              </span>
              <div class="flow-stats">
                <span>吞吐量: <strong class="highlight">{{ formatNumber(dataFlow.throughput) }}/s</strong></span>
                <span>总处理量: <strong class="highlight">{{ formatNumber(dataFlow.totalProcessed) }}</strong></span>
              </div>
            </div>
          </template>
          <div class="data-flow">
            <div class="flow-stage">
              <div class="stage-icon okx">
                <el-icon><Connection /></el-icon>
              </div>
              <div class="stage-info">
                <div class="stage-name">OKX WebSocket</div>
                <div class="stage-value">{{ formatNumber(dataFlow.okxReceived) }}</div>
                <div class="stage-label">实时行情</div>
              </div>
            </div>
            <div class="flow-arrow">→</div>

            <div class="flow-stage">
              <div class="stage-icon kafka">
                <el-icon><FolderOpened /></el-icon>
              </div>
              <div class="stage-info">
                <div class="stage-name">Kafka</div>
                <div class="stage-value">{{ formatNumber(dataFlow.kafkaBuffered) }}</div>
                <div class="stage-label">消息队列</div>
              </div>
            </div>
            <div class="flow-arrow">→</div>

            <div class="flow-stage">
              <div class="stage-icon flink">
                <el-icon><DataLine /></el-icon>
              </div>
              <div class="stage-info">
                <div class="stage-name">Flink处理</div>
                <div class="stage-value">{{ formatNumber(dataFlow.flinkProcessed) }}</div>
                <div class="stage-label">流计算</div>
              </div>
            </div>
            <div class="flow-arrow">→</div>

            <div class="flow-stage">
              <div class="stage-icon clickhouse">
                <el-icon><DocumentCopy /></el-icon>
              </div>
              <div class="stage-info">
                <div class="stage-name">ClickHouse</div>
                <div class="stage-value">{{ formatNumber(dataFlow.clickhouseStored) }}</div>
                <div class="stage-label">数据存储</div>
              </div>
            </div>
            <div class="flow-arrow">→</div>

            <div class="flow-stage">
              <div class="stage-icon alert">
                <el-icon><BellFilled /></el-icon>
              </div>
              <div class="stage-info">
                <div class="stage-name">预警生成</div>
                <div class="stage-value alert-num">{{ dataFlow.alertsGenerated }}</div>
                <div class="stage-label">实时监控</div>
              </div>
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <!-- 实时价格图表 + 预警分布 -->
    <el-row :gutter="20">
      <el-col :xs="24" :lg="16">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>
                <span class="live-indicator"></span>
                实时价格走势
              </span>
              <el-select v-model="selectedSymbol" size="small" style="width: 150px" @change="loadKlineData">
                <el-option label="BTC/USDT" value="BTCUSDT" />
                <el-option label="ETH/USDT" value="ETHUSDT" />
                <el-option label="BNB/USDT" value="BNBUSDT" />
                <el-option label="SOL/USDT" value="SOLUSDT" />
              </el-select>
            </div>
          </template>
          <v-chart :option="priceChartOption" style="height: 400px" autoresize />
        </el-card>
      </el-col>

      <el-col :xs="24" :lg="8">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>预警分布 - 按严重程度</span>
              <el-tag size="small" type="danger">实时</el-tag>
            </div>
          </template>
          <v-chart :option="alertDistributionChart" style="height: 400px" autoresize />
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
                <span class="live-indicator" v-if="latestAlerts.length > 0"></span>
                最新预警
                <el-badge v-if="unreadAlertCount > 0" :value="unreadAlertCount" />
              </span>
              <el-button type="primary" size="small" @click="$router.push('/alert')">
                查看全部预警
              </el-button>
            </div>
          </template>
          <el-table :data="latestAlerts" stripe :row-class-name="getAlertRowClass">
            <el-table-column prop="symbol" label="交易对" width="120">
              <template #default="{ row }">
                <el-tag>{{ row.symbol }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="alertType" label="类型" width="140">
              <template #default="{ row }">
                <el-tag :type="getAlertTypeTag(row.alertType)" size="small">
                  {{ getAlertTypeName(row.alertType) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="message" label="预警信息" show-overflow-tooltip />
            <el-table-column prop="severity" label="严重程度" width="100">
              <template #default="{ row }">
                <el-tag :type="getSeverityType(row.severity)" effect="dark">
                  {{ getSeverityName(row.severity) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="currentPrice" label="当前价格" width="120">
              <template #default="{ row }">
                ${{ formatPrice(row.currentPrice) }}
              </template>
            </el-table-column>
            <el-table-column prop="triggerTime" label="触发时间" width="180">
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
import { getMarketData, getKlineData } from '@/api/market'
import { getAlerts } from '@/api/alert'
import { CaretTop, CaretBottom, BellFilled, Connection, FolderOpened, DataLine, DocumentCopy } from '@element-plus/icons-vue'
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
const selectedSymbol = ref('BTCUSDT')
const latestAlerts = ref([])
const unreadAlertCount = ref(0)
const klineData = ref([])
const alertStats = ref({
  CRITICAL: 0,
  HIGH: 0,
  MEDIUM: 0,
  LOW: 0
})

// 价格图表配置
const priceChartOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    formatter: (params) => {
      const point = params[0]
      return `${point.name}<br/>价格: $${point.value}`
    }
  },
  xAxis: {
    type: 'category',
    data: klineData.value.map(k => new Date(k.timestamp).toLocaleTimeString()),
    boundaryGap: false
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

// 预警分布图表 - 饼图
const alertDistributionChart = computed(() => ({
  tooltip: {
    trigger: 'item',
    formatter: '{b}: {c} ({d}%)'
  },
  legend: {
    orient: 'horizontal',
    bottom: 10,
    data: ['严重', '高', '中', '低']
  },
  series: [{
    name: '预警分布',
    type: 'pie',
    radius: ['40%', '70%'],
    avoidLabelOverlap: false,
    itemStyle: {
      borderRadius: 10,
      borderColor: '#fff',
      borderWidth: 2
    },
    label: {
      show: true,
      formatter: '{b}\n{c}条'
    },
    emphasis: {
      label: {
        show: true,
        fontSize: 16,
        fontWeight: 'bold'
      }
    },
    data: [
      { value: alertStats.value.CRITICAL, name: '严重', itemStyle: { color: '#f5222d' } },
      { value: alertStats.value.HIGH, name: '高', itemStyle: { color: '#fa8c16' } },
      { value: alertStats.value.MEDIUM, name: '中', itemStyle: { color: '#fadb14' } },
      { value: alertStats.value.LOW, name: '低', itemStyle: { color: '#52c41a' } }
    ]
  }]
}))

// 加载市场数据
const loadMarketData = async () => {
  try {
    const res = await getMarketData()
    if (res && res.length > 0) {
      res.forEach(item => {
        if (item.symbol === 'BTCUSDT') {
          coreData.btcPrice = item.price || 0
          coreData.btcChange = item.changePercent24h || 0
          coreData.btcVolume = item.volume24h || 0
        } else if (item.symbol === 'ETHUSDT') {
          coreData.ethPrice = item.price || 0
          coreData.ethChange = item.changePercent24h || 0
          coreData.ethVolume = item.volume24h || 0
        }
      })
      serviceStatus.api = 'healthy'
    } else {
      console.warn('市场数据为空，请检查后端服务和数据采集')
      serviceStatus.api = 'warning'
    }
  } catch (error) {
    console.error('加载市场数据失败:', error)
    serviceStatus.api = 'error'
  }
}

// 加载K线数据
const loadKlineData = async () => {
  try {
    const res = await getKlineData(selectedSymbol.value, '1h', { limit: 24 })
    if (res && res.data && res.data.length > 0) {
      klineData.value = res.data
    } else {
      console.warn(`${selectedSymbol.value} K线数据为空，请检查Flink作业和ClickHouse数据`)
      klineData.value = []
    }
  } catch (error) {
    console.error('加载K线数据失败:', error)
    klineData.value = []
  }
}

// 加载预警数据
const loadAlerts = async () => {
  try {
    const res = await getAlerts({ current: 1, size: 10, orderBy: 'trigger_time', orderDirection: 'desc' })
    if (res && res.records) {
      latestAlerts.value = res.records.slice(0, 10)
      unreadAlertCount.value = res.records.filter(a => !a.isRead).length
      
      // 统计预警数量
      coreData.activeAlerts = res.total || 0
      coreData.criticalAlerts = res.records.filter(a => a.severity === 'CRITICAL').length
      coreData.highAlerts = res.records.filter(a => a.severity === 'HIGH').length
      
      if (res.records.length > 0) {
        coreData.latestAlertTime = new Date(res.records[0].triggerTime)
      }
      
      // 统计各级别预警
      alertStats.value = {
        CRITICAL: res.records.filter(a => a.severity === 'CRITICAL').length,
        HIGH: res.records.filter(a => a.severity === 'HIGH').length,
        MEDIUM: res.records.filter(a => a.severity === 'MEDIUM').length,
        LOW: res.records.filter(a => a.severity === 'LOW').length
      }
    }
  } catch (error) {
    console.error('加载预警数据失败:', error)
  }
}

// 更新数据流统计 - 从后端获取真实数据
const updateDataFlowStats = async () => {
  // TODO: 实现真实的数据流统计API
  // 目前保留基本计数器，等待后端提供数据流监控接口
  try {
    // 从预警数据中获取一些统计信息
    const alertRes = await getAlerts({ page: 1, size: 1 })
    if (alertRes && alertRes.total) {
      dataFlow.alertsGenerated = alertRes.total
    }
  } catch (error) {
    console.warn('无法获取数据流统计，将在后续版本中支持', error)
  }
}

// 工具函数
const formatPrice = (price) => {
  if (!price) return '0.00'
  return Number(price).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

const formatVolume = (volume) => {
  if (!volume) return '0'
  if (volume >= 1e9) return `${(volume / 1e9).toFixed(2)}B`
  if (volume >= 1e6) return `${(volume / 1e6).toFixed(2)}M`
  if (volume >= 1e3) return `${(volume / 1e3).toFixed(2)}K`
  return volume.toString()
}

const formatNumber = (num) => {
  if (!num) return '0'
  return Number(num).toLocaleString('en-US')
}

const formatTimeAgo = (time) => {
  if (!time) return '-'
  const now = new Date()
  const diff = now - new Date(time)
  const minutes = Math.floor(diff / 60000)
  if (minutes < 1) return '刚刚'
  if (minutes < 60) return `${minutes}分钟前`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours}小时前`
  const days = Math.floor(hours / 24)
  return `${days}天前`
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

onMounted(() => {
  loadMarketData()
  loadKlineData()
  loadAlerts()
  updateDataFlowStats()
  
  // 定时刷新
  refreshTimer = setInterval(() => {
    loadMarketData()
    loadAlerts()
    updateDataFlowStats()
  }, 5000)
})

onUnmounted(() => {
  if (refreshTimer) {
    clearInterval(refreshTimer)
  }
})
</script>

<style scoped lang="scss">
.dashboard {
  padding: 20px;
  
  .core-metrics {
    margin-bottom: 20px;
  }
  
  .metric-card {
    padding: 20px;
    border-radius: 8px;
    transition: all 0.3s;
    
    &.clickable {
      cursor: pointer;
      
      &:hover {
        transform: translateY(-4px);
        box-shadow: 0 8px 16px rgba(0,0,0,0.1);
      }
    }
    
    .metric-header {
      display: flex;
      align-items: center;
      margin-bottom: 15px;
      
      .crypto-icon {
        font-size: 24px;
        margin-right: 8px;
        font-weight: bold;
      }
      
      .metric-icon {
        font-size: 24px;
        margin-right: 8px;
      }
      
      .crypto-name {
        font-size: 14px;
        color: #666;
        font-weight: 500;
      }
    }
    
    .metric-value {
      font-size: 32px;
      font-weight: bold;
      margin-bottom: 10px;
      
      &.alert-value {
        display: flex;
        align-items: center;
        gap: 10px;
      }
    }
    
    .metric-change {
      font-size: 16px;
      margin-bottom: 8px;
      display: flex;
      align-items: center;
      gap: 4px;
      
      &.up {
        color: #52c41a;
      }
      
      &.down {
        color: #f5222d;
      }
    }
    
    .metric-detail {
      margin-bottom: 8px;
      font-size: 14px;
      
      .critical-count {
        color: #f5222d;
        font-weight: 500;
      }
      
      .high-count {
        color: #fa8c16;
        font-weight: 500;
      }
      
      .divider {
        margin: 0 8px;
        color: #d9d9d9;
      }
      
      &.services {
        display: flex;
        gap: 8px;
        
        span {
          padding: 2px 8px;
          border-radius: 4px;
          font-size: 12px;
          
          &.service-healthy {
            background: #f6ffed;
            color: #52c41a;
          }
          
          &.service-warning {
            background: #fffbe6;
            color: #faad14;
          }
          
          &.service-error {
            background: #fff1f0;
            color: #f5222d;
          }
        }
      }
    }
    
    .metric-volume {
      font-size: 12px;
      color: #999;
    }
  }
  
  .data-flow-row {
    margin-bottom: 20px;
  }
  
  .data-flow {
    display: flex;
    align-items: center;
    justify-content: space-around;
    padding: 30px 20px;
    
    .flow-stage {
      text-align: center;
      flex: 1;
      
      .stage-icon {
        width: 60px;
        height: 60px;
        border-radius: 50%;
        margin: 0 auto 12px;
        display: flex;
        align-items: center;
        justify-content: center;
        font-size: 28px;
        color: white;
        
        &.okx {
          background: linear-gradient(135deg, #1890ff, #096dd9);
        }
        
        &.kafka {
          background: linear-gradient(135deg, #52c41a, #389e0d);
        }
        
        &.flink {
          background: linear-gradient(135deg, #722ed1, #531dab);
        }
        
        &.clickhouse {
          background: linear-gradient(135deg, #faad14, #d48806);
        }
        
        &.alert {
          background: linear-gradient(135deg, #f5222d, #cf1322);
        }
      }
      
      .stage-info {
        .stage-name {
          font-weight: 500;
          margin-bottom: 8px;
        }
        
        .stage-value {
          font-size: 24px;
          font-weight: bold;
          color: #1890ff;
          margin-bottom: 4px;
          
          &.alert-num {
            color: #f5222d;
          }
        }
        
        .stage-label {
          font-size: 12px;
          color: #999;
        }
      }
    }
    
    .flow-arrow {
      font-size: 32px;
      color: #d9d9d9;
      margin: 0 10px;
    }
  }
  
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
      animation: pulse 2s infinite;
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
  
  @keyframes pulse {
    0%, 100% {
      opacity: 1;
      box-shadow: 0 0 8px rgba(82, 196, 26, 0.8);
    }
    50% {
      opacity: 0.6;
      box-shadow: 0 0 16px rgba(82, 196, 26, 1);
    }
  }
  
  .pulse-badge {
    animation: pulse-badge 1.5s infinite;
  }
  
  @keyframes pulse-badge {
    0%, 100% {
      transform: scale(1);
    }
    50% {
      transform: scale(1.1);
    }
  }
  
  :deep(.unread-row) {
    background-color: #e6f7ff !important;
    font-weight: 500;
  }
}
</style>
