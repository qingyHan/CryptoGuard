<template>
  <div
    class="evidence-card"
    :class="{ 'is-active': active, 'is-synthetic': isSynthetic }"
    :id="`evidence-card-${node.nodeId}`"
  >
    <!-- 头部信息 -->
    <div class="card-header">
      <div class="header-left">
        <el-tag :type="getNodeTypeTag(node.nodeType)" size="small" effect="dark" class="type-tag">
          {{ getNodeTypeName(node.nodeType) }}
        </el-tag>
        <span class="node-id">{{ node.nodeId }}</span>
        <el-tooltip v-if="isSynthetic" :content="syntheticTooltip" placement="top">
          <span class="provenance-badge" :title="syntheticTooltip" :aria-label="syntheticTooltip">
            <span class="provenance-icon">⚠</span>
            SYNTHETIC
          </span>
        </el-tooltip>
      </div>
      <div class="header-right">
        <span class="score-label">相关度</span>
        <span class="score-value" :class="getScoreClass(node.relevanceScore)">
          {{ (node.relevanceScore * 100).toFixed(0) }}%
        </span>
      </div>
    </div>

    <!-- 图表或内容主体 -->
    <div class="card-body">
      <!-- 1. K线快照渲染 -->
      <div v-if="node.nodeType === 'KLINE_SNAPSHOT'" class="chart-wrapper">
        <div class="snapshot-info" v-if="klineSummary">
          <span>周期: {{ klineSummary.interval }}</span>
          <span :class="klineSummary.change >= 0 ? 'text-up' : 'text-down'">
            区间变幅: {{ klineSummary.change >= 0 ? '+' : '' }}{{ klineSummary.change.toFixed(2) }}%
          </span>
        </div>
        <v-chart :option="klineOption" style="height: 150px" autoresize />
      </div>

      <!-- 2. 盘口深度渲染 -->
      <div v-else-if="node.nodeType === 'ORDERBOOK_SNAPSHOT'" class="chart-wrapper">
        <div class="snapshot-info" v-if="depthSummary">
          <span class="text-up">买单量: {{ depthSummary.bidVolume.toFixed(2) }}</span>
          <span class="text-down">卖单量: {{ depthSummary.askVolume.toFixed(2) }}</span>
          <span :class="depthSummary.imbalance >= 0 ? 'text-up' : 'text-down'">
            不平衡度: {{ (depthSummary.imbalance * 100).toFixed(1) }}%
          </span>
        </div>
        <v-chart :option="orderbookOption" style="height: 150px" autoresize />
      </div>

      <!-- 3. 成交脉冲渲染 -->
      <div v-else-if="node.nodeType === 'TRADE_BURST'" class="list-wrapper">
        <div class="trade-summary" v-if="tradeSummary">
          <div class="sum-item">
            <span class="label">买入笔数/量</span>
            <span class="value text-up"
              >{{ tradeSummary.buyCount }} / {{ tradeSummary.buyVol.toFixed(2) }}</span
            >
          </div>
          <div class="sum-item">
            <span class="label">卖出笔数/量</span>
            <span class="value text-down"
              >{{ tradeSummary.sellCount }} / {{ tradeSummary.sellVol.toFixed(2) }}</span
            >
          </div>
        </div>
        <el-scrollbar max-height="120px" class="custom-scrollbar">
          <table class="data-table">
            <thead>
              <tr>
                <th>价格</th>
                <th>数量</th>
                <th>性质</th>
                <th>时间</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="(t, idx) in parsedPayload"
                :key="idx"
                :class="t.m ? 'row-sell' : 'row-buy'"
              >
                <td>${{ Number(t.p).toFixed(2) }}</td>
                <td>{{ Number(t.q).toFixed(4) }}</td>
                <td>{{ t.m ? 'SELL' : 'BUY' }}</td>
                <td>{{ formatTimeOnly(t.T) }}</td>
              </tr>
            </tbody>
          </table>
        </el-scrollbar>
      </div>

      <!-- 4. 巨鲸链上转移 -->
      <div v-else-if="node.nodeType === 'ON_CHAIN_EVENT'" class="list-wrapper">
        <div v-for="(tx, idx) in parsedPayload" :key="idx" class="tx-item">
          <div class="tx-title">
            <span class="tx-amount">{{ tx.amount }} {{ tx.asset }}</span>
            <el-tag size="small" type="danger" v-if="tx.valueUsd > 100000">大额</el-tag>
          </div>
          <div class="tx-line">
            <span class="addr-label">From:</span>
            <span class="addr-val" :title="tx.fromAddress">{{
              formatAddress(tx.fromAddress)
            }}</span>
          </div>
          <div class="tx-line">
            <span class="addr-label">To:</span>
            <span class="addr-val" :title="tx.toAddress">{{ formatAddress(tx.toAddress) }}</span>
          </div>
          <div class="tx-footer">
            <span>区块确认: {{ tx.confirmations || '已确认' }}</span>
            <el-link
              type="primary"
              :underline="false"
              size="small"
              v-if="tx.txHash"
              class="hash-link"
            >
              Hash: {{ formatAddress(tx.txHash) }}
            </el-link>
          </div>
        </div>
      </div>

      <!-- 5. 相似历史案例 -->
      <div v-else-if="node.nodeType === 'CASE_HISTORY'" class="analogy-wrapper">
        <div class="analogy-left">
          <div class="analogy-field">
            <span class="label">历史案例 ID:</span>
            <span class="value">{{ parsedPayload.caseId || node.nodeId }}</span>
          </div>
          <div class="analogy-field">
            <span class="label">匹配维度:</span>
            <span class="value">{{ parsedPayload.featuresCount || '30维向量' }}</span>
          </div>
          <div class="analogy-field">
            <span class="label">案例触发价:</span>
            <span class="value">${{ parsedPayload.triggerPrice || '-' }}</span>
          </div>
          <div class="analogy-field">
            <span class="label">30min 后资产变幅:</span>
            <span
              class="value font-bold"
              :class="(parsedPayload.postOutcomePct || 0) >= 0 ? 'text-up' : 'text-down'"
            >
              {{ (parsedPayload.postOutcomePct || 0) >= 0 ? '+' : ''
              }}{{ (parsedPayload.postOutcomePct || 0).toFixed(2) }}%
            </span>
          </div>
        </div>
        <div class="analogy-right">
          <v-chart :option="similarityGaugeOption" style="height: 100px; width: 100px" autoresize />
        </div>
      </div>

      <!-- 6. 模型预测 -->
      <div v-else-if="node.nodeType === 'MODEL_PREDICTION'" class="prediction-wrapper">
        <div class="pred-header">
          <span class="pred-title">AI 量化预测模型</span>
          <span class="pred-model-name">{{
            parsedPayload.modelName || 'RandomForestRegressor'
          }}</span>
        </div>
        <div class="pred-content">
          <div
            class="pred-indicator"
            :class="parsedPayload.direction === 'UP' ? 'is-up' : 'is-down'"
          >
            <div class="arrow-icon">{{ parsedPayload.direction === 'UP' ? '▲' : '▼' }}</div>
            <div class="direction-text">
              {{ parsedPayload.direction === 'UP' ? '看涨 (UP)' : '看跌 (DOWN)' }}
            </div>
          </div>
          <div class="pred-stats">
            <div class="stat-item">
              <span class="label">方向置信度</span>
              <span class="value">{{ ((parsedPayload.confidence || 0.5) * 100).toFixed(0) }}%</span>
            </div>
            <div class="stat-item">
              <span class="label">预期空间</span>
              <span
                class="value"
                :class="parsedPayload.direction === 'UP' ? 'text-up' : 'text-down'"
              >
                {{ parsedPayload.direction === 'UP' ? '+' : ''
                }}{{ (parsedPayload.expectedReturn || 0).toFixed(2) }}%
              </span>
            </div>
          </div>
        </div>
      </div>

      <!-- 7. 其他或通用 JSON 数据渲染 -->
      <div v-else class="generic-wrapper">
        <el-scrollbar max-height="120px">
          <pre class="json-code"><code>{{ parsedPayload }}</code></pre>
        </el-scrollbar>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { CandlestickChart, LineChart, BarChart, PieChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import dayjs from 'dayjs'
import { devWarn } from '@/utils/devLog'

// 注册所需图表组件
use([
  CanvasRenderer,
  CandlestickChart,
  LineChart,
  BarChart,
  PieChart,
  GridComponent,
  TooltipComponent
])

const props = defineProps({
  node: {
    type: Object,
    required: true
  },
  active: {
    type: Boolean,
    default: false
  }
})

const syntheticTooltip = '系统合成模拟数据，非真实观测'
const provenance = computed(() => String(props.node.provenance || 'OBSERVED').toUpperCase())
const isSynthetic = computed(() => provenance.value === 'SYNTHETIC')

// 解析 JSON 载荷
const parsedPayload = computed(() => {
  if (!props.node.payload) return {}
  try {
    return typeof props.node.payload === 'string'
      ? JSON.parse(props.node.payload)
      : props.node.payload
  } catch (e) {
    devWarn('解析节点 payload 失败:', e)
    return {}
  }
})

// 帮助函数：节点类型名称与颜色映射
const getNodeTypeName = (type) => {
  const map = {
    MARKET_EVENT: '突发预警',
    KLINE_SNAPSHOT: 'K线快照',
    ORDERBOOK_SNAPSHOT: '盘口深度',
    TRADE_BURST: '成交脉冲',
    ON_CHAIN_EVENT: '巨鲸链上',
    MACRO_CLOCK: '宏观时钟',
    FEATURE: '量化特征',
    CASE_HISTORY: '相似案例',
    MODEL_PREDICTION: '模型预测'
  }
  return map[type] || type
}

const getNodeTypeTag = (type) => {
  const map = {
    MARKET_EVENT: 'danger',
    KLINE_SNAPSHOT: 'primary',
    ORDERBOOK_SNAPSHOT: 'success',
    TRADE_BURST: 'warning',
    ON_CHAIN_EVENT: 'info',
    MACRO_CLOCK: '',
    FEATURE: 'info',
    CASE_HISTORY: 'warning',
    MODEL_PREDICTION: 'danger'
  }
  return map[type] || ''
}

const getScoreClass = (score) => {
  if (score >= 0.8) return 'score-high'
  if (score >= 0.5) return 'score-medium'
  return 'score-low'
}

// 格式化时间与地址缩写
const formatTimeOnly = (timestamp) => {
  if (!timestamp) return ''
  return dayjs(timestamp).format('HH:mm:ss')
}

const formatAddress = (addr) => {
  if (!addr) return '-'
  if (addr.length <= 10) return addr
  return `${addr.substring(0, 6)}...${addr.substring(addr.length - 4)}`
}

// ── 1. K线图配置 ──
const klineSummary = computed(() => {
  if (props.node.nodeType !== 'KLINE_SNAPSHOT') return null
  const list = parsedPayload.value
  if (!Array.isArray(list) || list.length === 0) return null

  const first = list[0]
  const last = list[list.length - 1]
  const open = Number(first.open || 0)
  const close = Number(last.close || 0)
  const change = open !== 0 ? ((close - open) / open) * 100 : 0

  return {
    interval: first.interval || '1m',
    change
  }
})

const klineOption = computed(() => {
  if (props.node.nodeType !== 'KLINE_SNAPSHOT') return {}
  const list = parsedPayload.value
  if (!Array.isArray(list)) return {}

  const dates = list.map((item) => dayjs(item.openTime).format('HH:mm'))
  // ECharts K线坐标数据: [open, close, low, high]
  const data = list.map((item) => [
    Number(item.open),
    Number(item.close),
    Number(item.low),
    Number(item.high)
  ])

  return {
    grid: { left: '10%', right: '5%', top: '10%', bottom: '20%' },
    xAxis: {
      type: 'category',
      data: dates,
      axisLine: { lineStyle: { color: '#475569' } },
      axisLabel: { color: '#94a3b8', fontSize: 10 }
    },
    yAxis: {
      type: 'value',
      scale: true,
      splitLine: { lineStyle: { color: '#334155' } },
      axisLabel: { color: '#94a3b8', fontSize: 10 }
    },
    series: [
      {
        type: 'candlestick',
        data: data,
        itemStyle: {
          color: '#ef4444', // 阴线 (下降) - 契合海外暗黑科技感绿涨红跌
          color0: '#22c55e', // 阳线 (上升)
          borderColor: '#ef4444',
          borderColor0: '#22c55e'
        }
      }
    ],
    tooltip: {
      trigger: 'axis',
      backgroundColor: '#1e293b',
      borderColor: '#334155',
      textStyle: { color: '#f8fafc', fontSize: 11 }
    }
  }
})

// ── 2. 深度盘口配置 ──
const depthSummary = computed(() => {
  if (props.node.nodeType !== 'ORDERBOOK_SNAPSHOT') return null
  const data = parsedPayload.value
  const bids = data.bids || []
  const asks = data.asks || []

  const bidVolume = bids.reduce((sum, item) => sum + Number(item[1] || 0), 0)
  const askVolume = asks.reduce((sum, item) => sum + Number(item[1] || 0), 0)

  const total = bidVolume + askVolume
  const imbalance = total !== 0 ? (bidVolume - askVolume) / total : 0

  return {
    bidVolume,
    askVolume,
    imbalance
  }
})

const orderbookOption = computed(() => {
  if (props.node.nodeType !== 'ORDERBOOK_SNAPSHOT') return {}
  const data = parsedPayload.value
  const bids = [...(data.bids || [])].reverse() // 买单升序
  const asks = data.asks || [] // 卖单升序

  const xAxisData = []
  const bidDepths = []
  const askDepths = []

  let bidAcc = 0
  bids.forEach((b) => {
    xAxisData.push(Number(b[0]))
    bidAcc += Number(b[1])
    bidDepths.push(bidAcc)
    askDepths.push(null)
  })

  let askAcc = 0
  asks.forEach((a) => {
    xAxisData.push(Number(a[0]))
    askAcc += Number(a[1])
    bidDepths.push(null)
    askDepths.push(askAcc)
  })

  return {
    grid: { left: '10%', right: '5%', top: '10%', bottom: '20%' },
    xAxis: {
      type: 'category',
      data: xAxisData.map((v) => v.toFixed(2)),
      axisLine: { lineStyle: { color: '#475569' } },
      axisLabel: { color: '#94a3b8', fontSize: 9 }
    },
    yAxis: {
      type: 'value',
      axisLabel: { color: '#94a3b8', fontSize: 9 },
      splitLine: { lineStyle: { color: '#334155' } }
    },
    series: [
      {
        name: 'Bids',
        type: 'line',
        data: bidDepths,
        showSymbol: false,
        smooth: true,
        lineStyle: { color: '#22c55e', width: 2 },
        areaStyle: { color: 'rgba(34, 197, 94, 0.2)' }
      },
      {
        name: 'Asks',
        type: 'line',
        data: askDepths,
        showSymbol: false,
        smooth: true,
        lineStyle: { color: '#ef4444', width: 2 },
        areaStyle: { color: 'rgba(239, 68, 68, 0.2)' }
      }
    ],
    tooltip: {
      trigger: 'axis',
      backgroundColor: '#1e293b',
      borderColor: '#334155',
      textStyle: { color: '#f8fafc', fontSize: 11 }
    }
  }
})

// ── 3. 成交脉冲统计 ──
const tradeSummary = computed(() => {
  if (props.node.nodeType !== 'TRADE_BURST') return null
  const list = parsedPayload.value
  if (!Array.isArray(list)) return null

  let buyCount = 0
  let buyVol = 0
  let sellCount = 0
  let sellVol = 0

  list.forEach((t) => {
    const vol = Number(t.q || 0)
    if (t.m) {
      sellCount++
      sellVol += vol
    } else {
      buyCount++
      buyVol += vol
    }
  })

  return { buyCount, buyVol, sellCount, sellVol }
})

// ── 5. 相似案例仪表盘配置 ──
const similarityGaugeOption = computed(() => {
  if (props.node.nodeType !== 'CASE_HISTORY') return {}
  const similarity = props.node.relevanceScore || 0.85

  return {
    series: [
      {
        type: 'pie',
        radius: ['75%', '90%'],
        startAngle: 90,
        label: {
          show: true,
          position: 'center',
          formatter: () => `${(similarity * 100).toFixed(0)}%`,
          fontSize: 16,
          fontWeight: 'bold',
          color: '#f8fafc'
        },
        data: [
          {
            value: similarity,
            name: 'Similarity',
            itemStyle: {
              color: {
                type: 'linear',
                x: 0,
                y: 0,
                x2: 0,
                y2: 1,
                colorStops: [
                  { offset: 0, color: '#c084fc' }, // 紫粉色高亮
                  { offset: 1, color: '#6366f1' }
                ]
              }
            }
          },
          {
            value: 1 - similarity,
            name: 'Remaining',
            itemStyle: { color: '#1e293b' }
          }
        ]
      }
    ]
  }
})
</script>

<style scoped lang="scss">
.evidence-card {
  border-radius: 12px;
  background: rgba(30, 41, 59, 0.45);
  backdrop-filter: blur(16px);
  -webkit-backdrop-filter: blur(16px);
  border: 1px solid rgba(255, 255, 255, 0.06);
  padding: 16px;
  margin-bottom: 14px;
  transition: all 0.3s cubic-bezier(0.4, 0, 0.2, 1);
  box-shadow: 0 4px 20px -2px rgba(0, 0, 0, 0.25);
  position: relative;
  overflow: hidden;

  &::before {
    content: '';
    position: absolute;
    top: 0;
    left: 0;
    width: 3px;
    height: 100%;
    background: transparent;
    transition: all 0.3s ease;
  }

  &:hover {
    transform: translateY(-2px);
    border-color: rgba(255, 255, 255, 0.15);
    background: rgba(30, 41, 59, 0.65);
    box-shadow: 0 10px 30px -10px rgba(192, 132, 252, 0.15);
  }

  &.is-active {
    border-color: rgba(192, 132, 252, 0.5);
    background: rgba(30, 41, 59, 0.8);
    box-shadow: 0 10px 30px -5px rgba(192, 132, 252, 0.3);

    &::before {
      background: linear-gradient(180deg, #c084fc 0%, #6366f1 100%);
    }
  }

  &.is-synthetic {
    background: rgba(30, 41, 59, 0.28);
    border-color: rgba(148, 163, 184, 0.2);
    box-shadow: 0 4px 16px -4px rgba(15, 23, 42, 0.35);
    filter: grayscale(0.35);

    &:hover {
      background: rgba(30, 41, 59, 0.4);
      border-color: rgba(148, 163, 184, 0.32);
      box-shadow: 0 8px 22px -12px rgba(148, 163, 184, 0.2);
    }

    .card-body {
      opacity: 0.78;
    }

    .type-tag,
    .score-value {
      opacity: 0.72;
    }
  }
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.04);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.type-tag {
  border-radius: 4px;
  font-weight: 600;
}

.node-id {
  font-size: 11px;
  color: #64748b;
  font-family: monospace;
}

.provenance-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 18px;
  padding: 0 6px;
  border-radius: 6px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: rgba(148, 163, 184, 0.12);
  color: #cbd5e1;
  font-family: monospace;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0;
  line-height: 1;
  cursor: help;
}

.provenance-icon {
  font-family: system-ui, sans-serif;
  font-size: 11px;
  line-height: 1;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
}

.score-label {
  color: #64748b;
}

.score-value {
  font-weight: 700;
  font-family: monospace;

  &.score-high {
    color: #f43f5e;
  }
  &.score-medium {
    color: #f59e0b;
  }
  &.score-low {
    color: #94a3b8;
  }
}

.card-body {
  width: 100%;
}

.chart-wrapper {
  width: 100%;
}

.snapshot-info {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: #94a3b8;
  margin-bottom: 8px;
  padding: 0 4px;
}

.text-up {
  color: #22c55e !important;
}

.text-down {
  color: #ef4444 !important;
}

.list-wrapper {
  padding: 4px 0;
}

.trade-summary {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  background: rgba(15, 23, 42, 0.3);
  padding: 8px;
  border-radius: 6px;
  margin-bottom: 8px;
  font-size: 11px;

  .sum-item {
    display: flex;
    flex-direction: column;
    gap: 2px;

    .label {
      color: #64748b;
    }
    .value {
      font-weight: 700;
    }
  }
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 11px;
  color: #cbd5e1;

  th,
  td {
    padding: 6px 4px;
    text-align: left;
  }

  th {
    color: #64748b;
    font-weight: 600;
    border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  }

  tbody tr {
    transition: background 0.2s ease;

    &:hover {
      background: rgba(255, 255, 255, 0.03);
    }
  }

  .row-buy td {
    color: #22c55e;
  }

  .row-sell td {
    color: #ef4444;
  }
}

.tx-item {
  background: rgba(15, 23, 42, 0.25);
  border-radius: 8px;
  padding: 10px;
  margin-bottom: 8px;
  border: 1px solid rgba(255, 255, 255, 0.03);

  &:last-child {
    margin-bottom: 0;
  }
}

.tx-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;

  .tx-amount {
    font-size: 13px;
    font-weight: 700;
    color: #f8fafc;
  }
}

.tx-line {
  display: flex;
  gap: 8px;
  font-size: 11px;
  margin-bottom: 4px;

  .addr-label {
    color: #64748b;
    width: 36px;
  }
  .addr-val {
    color: #94a3b8;
    font-family: monospace;
  }
}

.tx-footer {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 10px;
  color: #64748b;
  margin-top: 8px;
  border-top: 1px dotted rgba(255, 255, 255, 0.05);
  padding-top: 6px;

  .hash-link {
    font-size: 10px;
    font-family: monospace;
  }
}

.analogy-wrapper {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
}

.analogy-left {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.analogy-field {
  display: flex;
  justify-content: space-between;
  font-size: 11px;

  .label {
    color: #64748b;
  }
  .value {
    color: #cbd5e1;
    font-family: monospace;
  }
  .font-bold {
    font-weight: 700;
  }
}

.analogy-right {
  display: flex;
  justify-content: center;
  align-items: center;
}

.prediction-wrapper {
  background: rgba(15, 23, 42, 0.2);
  border-radius: 8px;
  padding: 12px;
  border: 1px solid rgba(255, 255, 255, 0.03);
}

.pred-header {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  margin-bottom: 10px;

  .pred-title {
    color: #64748b;
  }
  .pred-model-name {
    color: #c084fc;
    font-weight: 600;
  }
}

.pred-content {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.pred-indicator {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 8px;

  &.is-up {
    background: rgba(34, 197, 94, 0.12);
    color: #22c55e;
  }

  &.is-down {
    background: rgba(239, 68, 68, 0.12);
    color: #ef4444;
  }

  .arrow-icon {
    font-size: 18px;
  }

  .direction-text {
    font-size: 12px;
    font-weight: 700;
  }
}

.pred-stats {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 11px;
  text-align: right;

  .stat-item {
    display: flex;
    justify-content: flex-end;
    gap: 8px;

    .label {
      color: #64748b;
    }
    .value {
      font-weight: 700;
      color: #f8fafc;
    }
  }
}

.generic-wrapper {
  background: rgba(15, 23, 42, 0.4);
  border-radius: 6px;
  padding: 8px;
}

.json-code {
  margin: 0;
  font-size: 10px;
  font-family: monospace;
  color: #a7f3d0;
  white-space: pre-wrap;
  word-break: break-all;
}

.custom-scrollbar {
  :deep(.el-scrollbar__bar) {
    opacity: 0.5;
  }
}
</style>
