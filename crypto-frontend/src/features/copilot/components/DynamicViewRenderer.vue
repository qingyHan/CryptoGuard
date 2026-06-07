<template>
  <div class="dynamic-view-container">
    <!-- 头部场景标题与控制 -->
    <div class="view-header" v-if="title">
      <div class="title-wrapper">
        <span class="pulse-dot" :class="viewTypeClass"></span>
        <span class="view-title">{{ title }}</span>
      </div>
      <div class="type-badge">
        <el-tag size="small" :type="viewTypeTagType" effect="plain">{{ viewTypeName }}</el-tag>
      </div>
    </div>

    <!-- 核心渲染区域 -->
    <div class="view-body">
      <!-- 1. K线走势走势图 (KLINE_TREND) -->
      <div v-if="type === 'KLINE_TREND'" class="chart-wrapper">
        <div class="kline-summary" v-if="klineSummary">
          <span class="symbol-text">{{ symbol }}</span>
          <span :class="klineSummary.change >= 0 ? 'text-up' : 'text-down'">
            区间幅度: {{ klineSummary.change >= 0 ? '+' : '' }}{{ klineSummary.change.toFixed(2) }}%
          </span>
          <span class="price-bounds">最高: ${{ klineSummary.high.toFixed(2) }} 最低: ${{ klineSummary.low.toFixed(2) }}</span>
        </div>
        <v-chart :option="klineOption" style="height: 320px; width: 100%" autoresize />
      </div>

      <!-- 2. 盘口深度图 (ORDERBOOK_SNAPSHOT / ORDERBOOK_AREA) -->
      <div v-else-if="type === 'ORDERBOOK_AREA' || type === 'ORDERBOOK_SNAPSHOT'" class="chart-wrapper">
        <div class="depth-summary" v-if="depthSummary">
          <span class="summary-item">中间价: <strong class="text-glow">${{ depthSummary.midPrice.toFixed(2) }}</strong></span>
          <span class="summary-item text-up">买盘总量: {{ depthSummary.bidTotal.toFixed(2) }}</span>
          <span class="summary-item text-down">卖盘总量: {{ depthSummary.askTotal.toFixed(2) }}</span>
          <span class="summary-item" :class="depthSummary.imbalance >= 0 ? 'text-up' : 'text-down'">
            盘口倾斜度: {{ (depthSummary.imbalance * 100).toFixed(1) }}%
          </span>
        </div>
        <v-chart :option="depthOption" style="height: 280px; width: 100%" autoresize />
      </div>

      <!-- 3. 成交脉冲图表 (TRADE_BURST) -->
      <div v-else-if="type === 'TRADE_BURST'" class="burst-wrapper">
        <div class="burst-grid">
          <div class="burst-chart-side">
            <div class="burst-metric-card">
              <span class="label">买单成交量</span>
              <span class="value text-up">{{ tradeSummary.buyVolume.toFixed(2) }}</span>
              <span class="pct font-mono">占比: {{ tradeSummary.buyPct.toFixed(1) }}%</span>
            </div>
            <div class="burst-metric-card">
              <span class="label">卖单成交量</span>
              <span class="value text-down">{{ tradeSummary.sellVolume.toFixed(2) }}</span>
              <span class="pct font-mono">占比: {{ tradeSummary.sellPct.toFixed(1) }}%</span>
            </div>
            <v-chart :option="tradeRatioOption" style="height: 140px; width: 100%" autoresize />
          </div>
          
          <div class="burst-table-side">
            <div class="table-header">高频大单成交明细</div>
            <el-scrollbar max-height="240px">
              <table class="burst-table">
                <thead>
                  <tr>
                    <th>价格</th>
                    <th>数量</th>
                    <th>成交额(USD)</th>
                    <th>性质</th>
                    <th>时间</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(t, idx) in sortedTrades" :key="idx" :class="t.maker ? 'row-sell' : 'row-buy'">
                    <td class="font-mono">${{ Number(t.price).toLocaleString(undefined, {minimumFractionDigits: 2}) }}</td>
                    <td class="font-mono">{{ Number(t.qty).toFixed(4) }}</td>
                    <td class="font-mono">${{ Number(t.price * t.qty).toLocaleString(undefined, {maximumFractionDigits: 0}) }}</td>
                    <td>
                      <span class="badge" :class="t.maker ? 'sell' : 'buy'">{{ t.maker ? 'SELL' : 'BUY' }}</span>
                    </td>
                    <td class="font-mono text-muted">{{ formatTimeOnly(t.time) }}</td>
                  </tr>
                </tbody>
              </table>
            </el-scrollbar>
          </div>
        </div>
      </div>

      <!-- 4. 巨鲸链上转移图 (ONCHAIN_FLOW) -->
      <div v-else-if="type === 'ONCHAIN_FLOW'" class="onchain-flow-wrapper">
        <!-- 巨鲸转移拓扑关系流 -->
        <div class="flow-layout">
          <div class="flow-chart-container">
            <v-chart :option="onChainGraphOption" style="height: 280px; width: 100%" autoresize />
          </div>
          
          <div class="flow-list">
            <div class="flow-header">大额转账详情</div>
            <el-scrollbar max-height="240px">
              <div class="flow-item" v-for="(tx, idx) in onChainTransfers" :key="idx">
                <div class="flow-meta">
                  <span class="amount-tag font-bold text-glow">{{ tx.amount.toLocaleString() }} {{ tx.asset }}</span>
                  <el-tag size="small" type="danger" v-if="tx.valueUsd > 1000000">超大额鲸鱼</el-tag>
                  <span class="usd font-mono">${{ (tx.valueUsd || 0).toLocaleString(undefined, {maximumFractionDigits:0}) }}</span>
                </div>
                <div class="flow-path">
                  <div class="address-box">
                    <span class="label">From:</span>
                    <span class="address" :title="tx.fromAddress">{{ formatAddress(tx.fromAddress) }}</span>
                  </div>
                  <el-icon class="arrow-right"><Right /></el-icon>
                  <div class="address-box">
                    <span class="label">To:</span>
                    <span class="address" :title="tx.toAddress">{{ formatAddress(tx.toAddress) }}</span>
                  </div>
                </div>
                <div class="flow-footer">
                  <span class="time font-mono">{{ formatDateTime(tx.blockTime) }}</span>
                  <span class="hash font-mono" :title="tx.txHash">Tx: {{ formatAddress(tx.txHash) }}</span>
                </div>
              </div>
            </el-scrollbar>
          </div>
        </div>
      </div>

      <!-- 5. 反事实双轨对比图 (COUNTERFACTUAL_DOUBLE_TRACK) -->
      <div v-else-if="type === 'COUNTERFACTUAL_DOUBLE_TRACK' || type === 'SANDBOX_REPLAY'" class="chart-wrapper">
        <div class="cf-alert-summary" v-if="sandboxNarrative">
          <div class="cf-narrative-box" v-html="parsedSandboxNarrative"></div>
        </div>
        <v-chart :option="doubleTrackOption" style="height: 380px; width: 100%" autoresize />
      </div>

      <!-- 6. 通用 JSON 数据展现 -->
      <div v-else class="fallback-json-box">
        <el-scrollbar max-height="240px">
          <pre class="json-code"><code>{{ prettyJson }}</code></pre>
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
import { CandlestickChart, LineChart, BarChart, PieChart, GraphChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent, MarkLineComponent, MarkPointComponent, TitleComponent } from 'echarts/components'
import { Right } from '@element-plus/icons-vue'
import dayjs from 'dayjs'

// 注册所需图表组件
use([
  CanvasRenderer,
  CandlestickChart,
  LineChart,
  BarChart,
  PieChart,
  GraphChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  MarkLineComponent,
  MarkPointComponent,
  TitleComponent
])

const props = defineProps({
  type: {
    type: String,
    required: true // 支持 KLINE_TREND, ORDERBOOK_AREA, TRADE_BURST, ONCHAIN_FLOW, COUNTERFACTUAL_DOUBLE_TRACK
  },
  title: {
    type: String,
    default: ''
  },
  symbol: {
    type: String,
    default: 'BTCUSDT'
  },
  data: {
    type: [Object, Array, String],
    required: true
  }
})

// 解析底层 JSON 数据源
const parsedData = computed(() => {
  if (!props.data) return {}
  try {
    return typeof props.data === 'string' ? JSON.parse(props.data) : props.data
  } catch (e) {
    console.warn('解析 DSL 看板数据源失败:', e)
    return {}
  }
})

// 通用 JSON 兜底展现：美化输出，避免对象被渲染成 [object Object]
const prettyJson = computed(() => {
  try {
    return JSON.stringify(parsedData.value, null, 2)
  } catch {
    return String(props.data)
  }
})

// 辅助方法：场景类型名称与标记映射
const viewTypeName = computed(() => {
  const map = {
    KLINE_TREND: 'K线趋势图',
    ORDERBOOK_AREA: '盘口深度图',
    ORDERBOOK_SNAPSHOT: '盘口深度图',
    TRADE_BURST: '成交大单脉冲',
    ONCHAIN_FLOW: '巨鲸链上流水',
    COUNTERFACTUAL_DOUBLE_TRACK: '反事实模拟沙箱',
    SANDBOX_REPLAY: '反事实模拟沙箱'
  }
  return map[props.type] || '量化数据看板'
})

const viewTypeTagType = computed(() => {
  const map = {
    KLINE_TREND: 'success',
    ORDERBOOK_AREA: 'warning',
    ORDERBOOK_SNAPSHOT: 'warning',
    TRADE_BURST: 'danger',
    ONCHAIN_FLOW: 'info',
    COUNTERFACTUAL_DOUBLE_TRACK: 'primary',
    SANDBOX_REPLAY: 'primary'
  }
  return map[props.type] || 'info'
})

const viewTypeClass = computed(() => {
  return props.type.toLowerCase().replace('_', '-')
})

// ══════════════════════════════════════════════════════════
// 1. K 线走势分析 (KLINE_TREND) 属性处理
// ══════════════════════════════════════════════════════════
const klines = computed(() => {
  if (Array.isArray(parsedData.value)) {
    return parsedData.value
  }
  return parsedData.value.klines || []
})

const klineSummary = computed(() => {
  const list = klines.value
  if (!list || list.length === 0) return null
  
  const first = list[0]
  const last = list[list.length - 1]
  const firstClose = Number(first.close || first[4] || 0)
  const lastClose = Number(last.close || last[4] || 0)
  const change = ((lastClose - firstClose) / firstClose) * 100

  let high = -Infinity
  let low = Infinity
  list.forEach(k => {
    const h = Number(k.high || k[2] || -Infinity)
    const l = Number(k.low || k[3] || Infinity)
    if (h > high) high = h
    if (l < low) low = l
  })

  return {
    change,
    high,
    low,
    interval: parsedData.value.interval || '1m'
  }
})

const klineOption = computed(() => {
  const list = klines.value
  const categoryData = []
  const values = []
  const volumes = []

  list.forEach((k) => {
    // 兼容对象表示法及数组表示法
    const time = k.openTime || k.time || k[0]
    const open = Number(k.open || k[1])
    const close = Number(k.close || k[4])
    const low = Number(k.low || k[3])
    const high = Number(k.high || k[2])
    const vol = Number(k.volume || k[5] || 0)

    categoryData.push(dayjs(time).format('MM-DD HH:mm'))
    values.push([open, close, low, high])
    volumes.push(vol)
  })

  // 标出中间点 (通常是预警触发时刻)
  const midIndex = Math.floor(list.length / 2)
  const triggerTimeLabel = list[midIndex] ? dayjs(list[midIndex].openTime || list[midIndex][0]).format('MM-DD HH:mm') : ''

  return {
    backgroundColor: 'transparent',
    grid: [
      { left: '8%', right: '4%', height: '65%', top: '5%' },
      { left: '8%', right: '4%', top: '75%', height: '18%' }
    ],
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross', lineStyle: { color: 'rgba(255,255,255,0.15)' } },
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' }
    },
    xAxis: [
      {
        type: 'category',
        data: categoryData,
        boundaryGap: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 10 },
        splitLine: { show: false }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: categoryData,
        boundaryGap: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { show: false },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
      },
      {
        scale: true,
        gridIndex: 1,
        splitNumber: 2,
        axisLabel: { show: false },
        axisLine: { show: false },
        axisTick: { show: false },
        splitLine: { show: false }
      }
    ],
    series: [
      {
        type: 'candlestick',
        data: values,
        itemStyle: {
          color: '#10b981',
          color0: '#ef4444',
          borderColor: '#10b981',
          borderColor0: '#ef4444'
        },
        markLine: triggerTimeLabel ? {
          symbol: ['none', 'none'],
          data: [
            {
              xAxis: triggerTimeLabel,
              lineStyle: { color: '#a78bfa', type: 'dashed', width: 1.5 },
              label: {
                show: true,
                position: 'end',
                formatter: '预警点位',
                color: '#a78bfa',
                fontSize: 10,
                backgroundColor: 'rgba(15, 23, 42, 0.85)',
                padding: [2, 4],
                borderRadius: 4
              }
            }
          ]
        } : undefined
      },
      {
        name: '成交量',
        type: 'bar',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: volumes,
        itemStyle: {
          color: (params) => {
            const val = values[params.dataIndex]
            if (val && val[1] >= val[0]) {
              return 'rgba(16, 185, 129, 0.4)'
            }
            return 'rgba(239, 68, 68, 0.4)'
          }
        }
      }
    ]
  }
})

// ══════════════════════════════════════════════════════════
// 2. 盘口深度 (ORDERBOOK_AREA) 属性处理
// ══════════════════════════════════════════════════════════
const bids = computed(() => parsedData.value.bids || [])
const asks = computed(() => parsedData.value.asks || [])

const depthSummary = computed(() => {
  const bList = bids.value
  const aList = asks.value
  if (bList.length === 0 || aList.length === 0) return null

  const bestBid = Number(bList[0][0])
  const bestAsk = Number(aList[0][0])
  const midPrice = (bestBid + bestAsk) / 2

  let bidTotal = 0
  let askTotal = 0
  bList.forEach(b => bidTotal += Number(b[1]))
  aList.forEach(a => askTotal += Number(a[1]))

  const imbalance = (bidTotal - askTotal) / (bidTotal + askTotal)

  return {
    midPrice,
    bidTotal,
    askTotal,
    imbalance
  }
})

const depthOption = computed(() => {
  const bList = [...bids.value].sort((a, b) => Number(a[0]) - Number(b[0])) // 升序，以便连续画线
  const aList = [...asks.value].sort((a, b) => Number(a[0]) - Number(b[0]))

  // 累加深度计算
  let cumBidVol = 0
  const bidPoints = []
  for (let i = bList.length - 1; i >= 0; i--) {
    cumBidVol += Number(bList[i][1])
    bidPoints.push([Number(bList[i][0]), cumBidVol])
  }
  bidPoints.reverse() // 还原回价格升序

  let cumAskVol = 0
  const askPoints = []
  for (let i = 0; i < aList.length; i++) {
    cumAskVol += Number(aList[i][1])
    askPoints.push([Number(aList[i][0]), cumAskVol])
  }

  return {
    backgroundColor: 'transparent',
    grid: { left: '8%', right: '5%', top: '10%', bottom: '15%' },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'line', lineStyle: { color: 'rgba(255,255,255,0.1)' } },
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' },
      formatter: (params) => {
        let res = ''
        params.forEach(p => {
          res += `<span style="display:inline-block;margin-right:5px;border-radius:10px;width:9px;height:9px;background-color:${p.color}"></span>`
          res += `${p.seriesName}: 价格 <strong>$${Number(p.value[0]).toFixed(2)}</strong>, 深度总量 <strong>${Number(p.value[1]).toFixed(2)}</strong><br/>`
        })
        return res
      }
    },
    xAxis: {
      type: 'value',
      scale: true,
      axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
      axisLabel: { color: '#64748b', fontSize: 10 },
      splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
    },
    yAxis: {
      type: 'value',
      axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
      axisLabel: { color: '#64748b', fontSize: 10 },
      splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
    },
    series: [
      {
        name: '买单深度 (Bids)',
        type: 'line',
        data: bidPoints,
        step: 'end',
        symbol: 'none',
        lineStyle: { color: '#10b981', width: 2 },
        areaStyle: {
          color: {
            type: 'linear',
            x: 0, y: 0, x2: 0, y2: 1,
            colorStops: [
              { offset: 0, color: 'rgba(16, 185, 129, 0.25)' },
              { offset: 1, color: 'rgba(16, 185, 129, 0.01)' }
            ]
          }
        }
      },
      {
        name: '卖单深度 (Asks)',
        type: 'line',
        data: askPoints,
        step: 'start',
        symbol: 'none',
        lineStyle: { color: '#ef4444', width: 2 },
        areaStyle: {
          color: {
            type: 'linear',
            x: 0, y: 0, x2: 0, y2: 1,
            colorStops: [
              { offset: 0, color: 'rgba(239, 68, 68, 0.25)' },
              { offset: 1, color: 'rgba(239, 68, 68, 0.01)' }
            ]
          }
        }
      }
    ]
  }
})

// ══════════════════════════════════════════════════════════
// 3. 成交脉冲 (TRADE_BURST) 属性处理
// ══════════════════════════════════════════════════════════
const trades = computed(() => {
  if (Array.isArray(parsedData.value)) {
    return parsedData.value
  }
  return parsedData.value.trades || []
})

const sortedTrades = computed(() => {
  const list = trades.value
  return [...list].sort((a, b) => {
    const tA = new Date(a.eventTime || a.time || a.T || 0).getTime()
    const tB = new Date(b.eventTime || b.time || b.T || 0).getTime()
    return tB - tA // 最新的在最上面
  })
})

const tradeSummary = computed(() => {
  let buyVolume = 0
  let sellVolume = 0
  trades.value.forEach(t => {
    const vol = Number(t.price || 0) * Number(t.qty || 0)
    if (t.maker || t.m) {
      sellVolume += vol
    } else {
      buyVolume += vol
    }
  })

  const total = buyVolume + sellVolume
  const buyPct = total > 0 ? (buyVolume / total) * 100 : 50
  const sellPct = total > 0 ? (sellVolume / total) * 100 : 50

  return {
    buyVolume,
    sellVolume,
    buyPct,
    sellPct
  }
})

const tradeRatioOption = computed(() => {
  return {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'item' },
    series: [
      {
        name: '主动成交构成',
        type: 'pie',
        radius: ['55%', '80%'],
        avoidLabelOverlap: false,
        label: { show: false },
        emphasis: { label: { show: false } },
        labelLine: { show: false },
        data: [
          { value: tradeSummary.value.buyVolume, name: 'BUY 主动买入', itemStyle: { color: '#10b981' } },
          { value: tradeSummary.value.sellVolume, name: 'SELL 主动卖出', itemStyle: { color: '#ef4444' } }
        ]
      }
    ]
  }
})

// ══════════════════════════════════════════════════════════
// 4. 巨鲸链上转移 (ONCHAIN_FLOW) 属性处理
// ══════════════════════════════════════════════════════════
const onChainTransfers = computed(() => {
  if (Array.isArray(parsedData.value)) {
    return parsedData.value
  }
  return parsedData.value.transfers || []
})

const onChainGraphOption = computed(() => {
  const transfers = onChainTransfers.value
  if (transfers.length === 0) return { title: { text: '暂无链上转移数据', textStyle: { color: '#64748b' } } }

  // 构造拓扑关系节点
  const nodeMap = new Map()
  const links = []

  transfers.slice(0, 10).forEach((tx, idx) => {
    const from = formatAddress(tx.fromAddress)
    const to = formatAddress(tx.toAddress)
    const amount = `${Math.round(tx.amount).toLocaleString()} ${tx.asset}`

    // 来源节点
    if (!nodeMap.has(from)) {
      nodeMap.set(from, {
        name: from,
        value: tx.fromAddress,
        symbolSize: 35,
        category: 0,
        itemStyle: { color: '#3b82f6', shadowBlur: 10, shadowColor: 'rgba(59, 130, 246, 0.4)' }
      })
    }
    // 去向节点
    if (!nodeMap.has(to)) {
      nodeMap.set(to, {
        name: to,
        value: tx.toAddress,
        symbolSize: 35,
        category: 1,
        itemStyle: { color: '#a78bfa', shadowBlur: 10, shadowColor: 'rgba(167, 139, 250, 0.4)' }
      })
    }

    links.push({
      source: from,
      target: to,
      value: amount,
      lineStyle: { width: Math.min(6, 1 + tx.valueUsd / 2000000), curveness: 0.15 },
      label: { show: true, formatter: amount, fontSize: 9, color: '#94a3b8' }
    })
  })

  const nodes = Array.from(nodeMap.values())

  return {
    backgroundColor: 'transparent',
    tooltip: {
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' },
      formatter: (params) => {
        if (params.dataType === 'edge') {
          return `大额资金转移: <strong>${params.value}</strong>`
        }
        return `钱包地址: <strong>${params.data.value}</strong>`
      }
    },
    series: [
      {
        type: 'graph',
        layout: 'force',
        data: nodes,
        links: links,
        roam: true,
        draggable: true,
        label: {
          show: true,
          position: 'bottom',
          color: '#f1f5f9',
          fontSize: 10
        },
        force: {
          repulsion: 150,
          edgeLength: 120,
          gravity: 0.05
        },
        edgeSymbol: ['circle', 'arrow'],
        edgeSymbolSize: [4, 8],
        lineStyle: {
          color: 'rgba(255,255,255,0.15)'
        }
      }
    ]
  }
})

// ══════════════════════════════════════════════════════════
// 5. 反事实双轨对比 (COUNTERFACTUAL_DOUBLE_TRACK) 属性处理
// ══════════════════════════════════════════════════════════
const sandboxNarrative = computed(() => parsedData.value.narrative || '')
const parsedSandboxNarrative = computed(() => {
  const content = sandboxNarrative.value
  if (!content) return ''
  // 极简 markdown 规则转换为 HTML
  return content
    .replace(/### (.*)/g, '<h4 class="cf-narrative-title">$1</h4>')
    .replace(/\n\n/g, '<br/>')
    .replace(/- \*\*(.*?)\*\*：/g, '<li><strong>$1</strong>: ')
    .replace(/`([^`]+)`/g, '<code class="cf-code font-mono">$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong class="text-glow">$1</strong>')
})

const doubleTrackOption = computed(() => {
  const res = parsedData.value
  const ts = res.timestamps || []
  const realP = res.realPrices || []
  const cfP = res.counterfactualPrices || []
  const realR = res.realRsi || []
  const cfR = res.counterfactualRsi || []

  if (ts.length === 0) return { title: { text: '反事实模拟轨迹为空', textStyle: { color: '#64748b' } } }

  const formattedTimestamps = ts.map(t => dayjs(t).format('HH:mm'))

  // 标出突变时刻 (通常是 targetTime)
  const targetTime = res.targetTime
  const targetLabel = targetTime ? dayjs(targetTime).format('HH:mm') : ''

  return {
    backgroundColor: 'transparent',
    grid: [
      { left: '8%', right: '5%', height: '42%', top: '5%' },
      { left: '8%', right: '5%', top: '55%', height: '35%' }
    ],
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross', lineStyle: { color: 'rgba(255,255,255,0.1)' } },
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' }
    },
    legend: {
      data: ['真实价格 (Real)', '反事实价格 (Counterfactual)', '真实 RSI', '反事实 RSI'],
      textStyle: { color: '#94a3b8', fontSize: 10 },
      top: '0%'
    },
    xAxis: [
      {
        type: 'category',
        data: formattedTimestamps,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9 },
        splitLine: { show: false }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: formattedTimestamps,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9 },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9, formatter: '${value}' },
        splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
      },
      {
        gridIndex: 1,
        min: 0,
        max: 100,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9 },
        splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
      }
    ],
    series: [
      {
        name: '真实价格 (Real)',
        type: 'line',
        data: realP,
        symbol: 'none',
        lineStyle: { color: '#8b5cf6', width: 2 },
        markLine: targetLabel ? {
          symbol: ['none', 'none'],
          data: [
            {
              xAxis: targetLabel,
              lineStyle: { color: '#eab308', type: 'dotted', width: 1.5 },
              label: { show: true, position: 'end', formatter: '事件剔除点', color: '#eab308', fontSize: 9 }
            }
          ]
        } : undefined
      },
      {
        name: '反事实价格 (Counterfactual)',
        type: 'line',
        data: cfP,
        symbol: 'none',
        lineStyle: { color: '#f59e0b', width: 1.5, type: 'dashed' }
      },
      {
        name: '真实 RSI',
        type: 'line',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: realR,
        symbol: 'none',
        lineStyle: { color: '#8b5cf6', width: 1.5 },
        markLine: {
          symbol: ['none', 'none'],
          data: [
            { yAxis: 70, lineStyle: { color: 'rgba(239, 68, 68, 0.4)', type: 'dashed' }, label: { show: false } },
            { yAxis: 30, lineStyle: { color: 'rgba(16, 185, 129, 0.4)', type: 'dashed' }, label: { show: false } }
          ]
        }
      },
      {
        name: '反事实 RSI',
        type: 'line',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: cfR,
        symbol: 'none',
        lineStyle: { color: '#f59e0b', width: 1.2, type: 'dashed' }
      }
    ]
  }
})

// ══════════════════════════════════════════════════════════
// 公共格式化助手
// ══════════════════════════════════════════════════════════
const formatTimeOnly = (t) => {
  if (!t) return '-'
  return dayjs(t).format('HH:mm:ss')
}

const formatDateTime = (t) => {
  if (!t) return '-'
  return dayjs(t).format('MM-DD HH:mm:ss')
}

const formatAddress = (addr) => {
  if (!addr) return '-'
  if (addr.length <= 10) return addr
  return `${addr.substring(0, 6)}...${addr.substring(addr.length - 4)}`
}
</script>

<style scoped lang="scss">
.dynamic-view-container {
  background: rgba(30, 41, 59, 0.25);
  border: 1px solid rgba(255, 255, 255, 0.06);
  border-radius: 12px;
  overflow: hidden;
  margin: 12px 0;
  box-shadow: 0 4px 20px rgba(0, 0, 0, 0.15);
  transition: all 0.3s cubic-bezier(0.4, 0, 0.2, 1);

  &:hover {
    border-color: rgba(255, 255, 255, 0.1);
    box-shadow: 0 6px 24px rgba(0, 0, 0, 0.25);
  }
}

.view-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: rgba(15, 23, 42, 0.45);
  border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  padding: 8px 16px;

  .title-wrapper {
    display: flex;
    align-items: center;
    gap: 8px;

    .pulse-dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: #94a3b8;

      &.kline-trend { background: #10b981; box-shadow: 0 0 8px #10b981; }
      &.orderbook-area { background: #f59e0b; box-shadow: 0 0 8px #f59e0b; }
      &.trade-burst { background: #ef4444; box-shadow: 0 0 8px #ef4444; }
      &.onchain-flow { background: #3b82f6; box-shadow: 0 0 8px #3b82f6; }
      &.counterfactual-double-track { background: #a78bfa; box-shadow: 0 0 8px #a78bfa; }
    }

    .view-title {
      font-size: 13px;
      font-weight: 700;
      color: #f1f5f9;
    }
  }
}

.view-body {
  padding: 12px;
}

.chart-wrapper {
  position: relative;
}

.kline-summary {
  display: flex;
  gap: 12px;
  font-size: 11px;
  color: #94a3b8;
  margin-bottom: 8px;
  padding: 4px 8px;
  background: rgba(15, 23, 42, 0.25);
  border-radius: 6px;

  .symbol-text {
    font-weight: 700;
    color: #f1f5f9;
  }
}

.depth-summary {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: #94a3b8;
  margin-bottom: 8px;
  padding: 4px 8px;
  background: rgba(15, 23, 42, 0.25);
  border-radius: 6px;

  .summary-item {
    font-family: monospace;
  }
}

/* 成交脉冲布局 */
.burst-wrapper {
  .burst-grid {
    display: grid;
    grid-template-columns: 180px 1fr;
    gap: 12px;
  }

  .burst-chart-side {
    display: flex;
    flex-direction: column;
    gap: 8px;

    .burst-metric-card {
      background: rgba(15, 23, 42, 0.3);
      border: 1px solid rgba(255, 255, 255, 0.04);
      border-radius: 8px;
      padding: 8px;
      display: flex;
      flex-direction: column;

      .label {
        font-size: 10px;
        color: #64748b;
      }
      .value {
        font-size: 14px;
        font-weight: 700;
        font-family: monospace;
      }
      .pct {
        font-size: 9px;
        color: #94a3b8;
      }
    }
  }

  .burst-table-side {
    display: flex;
    flex-direction: column;

    .table-header {
      font-size: 11px;
      font-weight: 700;
      color: #94a3b8;
      margin-bottom: 6px;
    }

    .burst-table {
      width: 100%;
      border-collapse: collapse;
      font-size: 11px;

      th {
        text-align: left;
        color: #64748b;
        padding: 4px 8px;
        background: rgba(15, 23, 42, 0.4);
        border-bottom: 1px solid rgba(255, 255, 255, 0.06);
        font-weight: 600;
      }

      td {
        padding: 6px 8px;
        border-bottom: 1px solid rgba(255, 255, 255, 0.03);
      }

      tr.row-buy td {
        background: rgba(16, 185, 129, 0.02);
      }
      tr.row-sell td {
        background: rgba(239, 68, 68, 0.02);
      }

      .badge {
        padding: 1px 4px;
        border-radius: 4px;
        font-size: 9px;
        font-weight: 700;
        
        &.buy {
          background: rgba(16, 185, 129, 0.15);
          color: #10b981;
        }
        &.sell {
          background: rgba(239, 68, 68, 0.15);
          color: #ef4444;
        }
      }
    }
  }
}

/* 巨鲸转移流水 */
.onchain-flow-wrapper {
  .flow-layout {
    display: grid;
    grid-template-columns: 1fr 240px;
    gap: 12px;
  }

  .flow-list {
    display: flex;
    flex-direction: column;

    .flow-header {
      font-size: 11px;
      font-weight: 700;
      color: #94a3b8;
      margin-bottom: 6px;
    }

    .flow-item {
      background: rgba(15, 23, 42, 0.3);
      border: 1px solid rgba(255, 255, 255, 0.04);
      border-radius: 8px;
      padding: 8px;
      margin-bottom: 6px;
      display: flex;
      flex-direction: column;
      gap: 4px;

      &:hover {
        border-color: rgba(59, 130, 246, 0.25);
      }

      .flow-meta {
        display: flex;
        justify-content: space-between;
        align-items: center;

        .amount-tag {
          font-size: 11px;
        }
        .usd {
          font-size: 10px;
          color: #64748b;
        }
      }

      .flow-path {
        display: flex;
        align-items: center;
        gap: 6px;
        background: rgba(15, 23, 42, 0.2);
        padding: 4px 6px;
        border-radius: 4px;

        .address-box {
          display: flex;
          flex-direction: column;
          flex: 1;

          .label {
            font-size: 8px;
            color: #64748b;
          }
          .address {
            font-size: 10px;
            font-family: monospace;
            color: #f1f5f9;
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
          }
        }

        .arrow-right {
          font-size: 12px;
          color: #64748b;
        }
      }

      .flow-footer {
        display: flex;
        justify-content: space-between;
        font-size: 9px;
        color: #64748b;
      }
    }
  }
}

/* 反事实沙箱样式 */
.cf-alert-summary {
  background: rgba(139, 92, 246, 0.08);
  border: 1px dashed rgba(139, 92, 246, 0.2);
  border-radius: 8px;
  padding: 10px 14px;
  margin-bottom: 12px;

  :deep(.cf-narrative-title) {
    font-size: 12px;
    font-weight: 700;
    color: #c084fc;
    margin: 0 0 6px 0;
    display: flex;
    align-items: center;
    gap: 4px;
  }

  :deep(li) {
    font-size: 11px;
    color: #cbd5e1;
    margin-bottom: 4px;
    list-style-type: none;
    padding-left: 12px;
    position: relative;
    line-height: 1.4;

    &::before {
      content: "•";
      position: absolute;
      left: 0;
      color: #c084fc;
    }
  }

  :deep(.cf-code) {
    background: rgba(15, 23, 42, 0.5);
    border: 1px solid rgba(255, 255, 255, 0.06);
    border-radius: 4px;
    padding: 1px 4px;
    color: #f472b6;
    font-size: 10px;
  }
}

/* 通用 JSON */
.fallback-json-box {
  background: rgba(15, 23, 42, 0.5);
  border: 1px solid rgba(255, 255, 255, 0.05);
  border-radius: 8px;
  padding: 8px;

  .json-code {
    margin: 0;
    font-size: 10px;
    font-family: monospace;
    color: #94a3b8;
    line-height: 1.3;
  }
}

// 辅助样式
.text-up {
  color: #10b981;
}
.text-down {
  color: #ef4444;
}
.text-muted {
  color: #64748b;
}
.font-mono {
  font-family: monospace;
}
.font-bold {
  font-weight: 700;
}
.text-glow {
  color: #c084fc;
  text-shadow: 0 0 8px rgba(192, 132, 252, 0.4);
}
.font-bold.text-glow {
  color: #e879f9;
  text-shadow: 0 0 8px rgba(232, 121, 249, 0.45);
}
</style>
