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
        <ProvenanceBadge :value="provenance" />
      </div>
      <div class="header-right">
        <span class="score-label">节点重要程度</span>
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
        <VChart :option="klineOption" style="height: 150px" autoresize />
      </div>

      <!-- 2. 盘口深度渲染 -->
      <div v-else-if="node.nodeType === 'ORDERBOOK_SNAPSHOT'" class="chart-wrapper">
        <div v-if="isSynthetic || isUnknown" class="provenance-warning" role="status">
          {{
            isSynthetic
              ? '当前盘口为系统合成数据，仅供示意，不代表真实挂单'
              : '盘口来源未声明，暂不作为真实观测使用'
          }}
        </div>
        <div class="snapshot-info" v-if="depthSummary">
          <span class="text-up">买单量: {{ depthSummary.bidVolume.toFixed(2) }}</span>
          <span class="text-down">卖单量: {{ depthSummary.askVolume.toFixed(2) }}</span>
          <span :class="depthSummary.imbalance >= 0 ? 'text-up' : 'text-down'">
            不平衡度: {{ (depthSummary.imbalance * 100).toFixed(1) }}%
          </span>
        </div>
        <VChart :option="orderbookOption" style="height: 150px" autoresize />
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
              v-if="caseOutcomePct !== null"
              class="value font-bold"
              :class="caseOutcomePct >= 0 ? 'text-up' : 'text-down'"
            >
              {{ caseOutcomePct >= 0 ? '+' : '' }}{{ (caseOutcomePct * 100).toFixed(2) }}%
            </span>
            <span v-else class="value outcome-pending">
              {{ caseOutcomeStatusLabel }}
            </span>
          </div>
        </div>
        <div class="analogy-right">
          <VChart
            v-if="caseSimilarity !== null"
            :option="similarityGaugeOption"
            style="height: 100px; width: 100px"
            autoresize
          />
          <span v-else>相似度未知</span>
          <span title="1/(1+L2 距离)，不是胜率">L2 距离映射分数</span>
        </div>
      </div>

      <!-- 6. 模型预测 -->
      <div v-else-if="node.nodeType === 'MODEL_PREDICTION'" class="prediction-wrapper">
        <div class="pred-header">
          <span class="pred-title">模型信号记录</span>
          <span class="pred-model-name">{{ modelPrediction.modelName }}</span>
        </div>
        <div class="pred-content">
          <div class="pred-indicator" :class="`is-${modelPrediction.tone}`">
            <div class="arrow-icon" aria-hidden="true">{{ modelPrediction.icon }}</div>
            <div class="direction-text">{{ modelPrediction.label }}</div>
          </div>
          <div class="pred-stats">
            <div class="stat-item">
              <span class="label">记录分数</span>
              <span class="value">{{ modelPrediction.scoreText }}</span>
            </div>
            <div class="stat-item">
              <span class="label">模型版本</span>
              <span class="value">{{ modelPrediction.modelVersion }}</span>
            </div>
          </div>
        </div>
        <div class="provenance-warning" role="status">{{ modelPrediction.scoreDescription }}</div>
        <div class="snapshot-info">信号时间：{{ modelPrediction.observedAt || '未提供' }}</div>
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
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import ProvenanceBadge from '@/components/ProvenanceBadge.vue'
import { buildKlineOption } from './dynamicViewKline'
import { buildDepthOption } from './dynamicViewOrderbook'
import {
  parseCaseOutcome,
  parseCaseSimilarity,
  parseModelPredictionEvidence
} from '@/contracts/cognition'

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

const { resolvedTheme } = useTheme()
const chartColors = computed(() => readChartTokens(resolvedTheme.value))

const provenance = computed(() => {
  const value = String(props.node.provenance || 'UNKNOWN').toUpperCase()
  return ['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN'].includes(value) ? value : 'UNKNOWN'
})
const isSynthetic = computed(() => provenance.value === 'SYNTHETIC')
const isUnknown = computed(() => provenance.value === 'UNKNOWN')
const modelPrediction = computed(() => parseModelPredictionEvidence(parsedPayload.value))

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

const caseOutcome = computed(() => parseCaseOutcome(parsedPayload.value))
const caseOutcomePct = computed(() => caseOutcome.value.value)
const caseOutcomeStatusLabel = computed(() => caseOutcome.value.label)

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
  return buildKlineOption(parsedPayload.value, chartColors.value)
})

// ── 2. 深度盘口配置 ──
const depthSummary = computed(() => {
  if (props.node.nodeType !== 'ORDERBOOK_SNAPSHOT') return null
  const data = parsedPayload.value
  const bids = Array.isArray(data.bids) ? data.bids : []
  const asks = Array.isArray(data.asks) ? data.asks : []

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
  return buildDepthOption(parsedPayload.value, chartColors.value)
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
const caseSimilarity = computed(() => parseCaseSimilarity(parsedPayload.value))
const similarityGaugeOption = computed(() => {
  const similarity = caseSimilarity.value
  if (props.node.nodeType !== 'CASE_HISTORY' || similarity === null) return {}

  return {
    series: [
      {
        type: 'pie',
        radius: ['75%', '90%'],
        startAngle: 90,
        label: {
          show: true,
          position: 'center',
          formatter: () => similarity.toFixed(4),
          fontSize: 16,
          fontWeight: 'bold',
          color: chartColors.value['color-text-primary']
        },
        data: [
          {
            value: similarity,
            name: 'Similarity',
            itemStyle: { color: chartColors.value['color-cognition'] }
          },
          {
            value: 1 - similarity,
            name: 'Remaining',
            itemStyle: { color: chartColors.value['color-bg-hover'] }
          }
        ]
      }
    ]
  }
})
</script>

<style scoped lang="scss">
.evidence-card {
  border-radius: var(--radius-xl);
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  padding: 16px;
  margin-bottom: 14px;
  transition: all var(--duration-slow) cubic-bezier(0.4, 0, 0.2, 1);
  box-shadow: var(--shadow-xs);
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
    transition: all var(--duration-slow) ease;
  }

  &:hover {
    border-color: var(--color-border-strong);
    background: var(--color-bg-hover);
  }

  &.is-active {
    border-color: var(--color-cognition-border);
    background: var(--color-cognition-bg);

    &::before {
      background: var(--color-cognition);
    }
  }

  &.is-synthetic {
    background: var(--color-bg-hover);
    border-color: var(--color-border-base);
    filter: grayscale(0.35);

    &:hover {
      background: var(--color-bg-elevated);
      border-color: var(--color-border-strong);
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
  border-bottom: 1px solid var(--color-border-light);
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
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
}

.outcome-pending {
  color: var(--color-text-secondary);
  font-weight: 600;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
}

.score-label {
  color: var(--color-text-secondary);
}

.score-value {
  font-weight: 700;
  font-family: var(--font-mono);

  &.score-high {
    color: var(--color-danger);
  }
  &.score-medium {
    color: var(--color-warning);
  }
  &.score-low {
    color: var(--color-text-tertiary);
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
  color: var(--color-text-tertiary);
  margin-bottom: 8px;
  padding: 0 4px;
}

.provenance-warning {
  margin-bottom: 8px;
  padding: 6px 8px;
  border: 1px dashed var(--color-warning);
  border-radius: var(--radius-md);
  background: var(--color-warning-bg);
  color: var(--color-warning-hover);
  font-size: 11px;
}

.text-up.text-up {
  color: var(--color-up);
}

.text-down.text-down {
  color: var(--color-down);
}

.list-wrapper {
  padding: 4px 0;
}

.trade-summary {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  background: var(--color-bg-hover);
  padding: 8px;
  border-radius: var(--radius-md);
  margin-bottom: 8px;
  font-size: 11px;

  .sum-item {
    display: flex;
    flex-direction: column;
    gap: 2px;

    .label {
      color: var(--color-text-secondary);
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
  color: var(--color-text-secondary);

  th,
  td {
    padding: 6px 4px;
    text-align: left;
  }

  th {
    color: var(--color-text-secondary);
    font-weight: 600;
    border-bottom: 1px solid var(--color-border-light);
  }

  tbody tr {
    transition: background var(--duration-base) ease;

    &:hover {
      background: var(--color-bg-hover);
    }
  }

  .row-buy td {
    color: var(--color-up);
  }

  .row-sell td {
    color: var(--color-down);
  }
}

.tx-item {
  background: var(--color-bg-hover);
  border-radius: var(--radius-lg);
  padding: 10px;
  margin-bottom: 8px;
  border: 1px solid var(--color-border-light);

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
    color: var(--color-text-primary);
  }
}

.tx-line {
  display: flex;
  gap: 8px;
  font-size: 11px;
  margin-bottom: 4px;

  .addr-label {
    color: var(--color-text-secondary);
    width: 36px;
  }
  .addr-val {
    color: var(--color-text-tertiary);
    font-family: var(--font-mono);
  }
}

.tx-footer {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 10px;
  color: var(--color-text-secondary);
  margin-top: 8px;
  border-top: 1px dotted var(--color-border-light);
  padding-top: 6px;

  .hash-link {
    font-size: 10px;
    font-family: var(--font-mono);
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
    color: var(--color-text-secondary);
  }
  .value {
    color: var(--color-text-secondary);
    font-family: var(--font-mono);
  }
  .font-bold {
    font-weight: 700;
  }
}

.analogy-right {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  justify-content: center;
  align-items: center;
}

.prediction-wrapper {
  min-width: 0;
  overflow-wrap: anywhere;
  background: var(--color-bg-hover);
  border-radius: var(--radius-lg);
  padding: 12px;
  border: 1px solid var(--color-border-light);
}

.pred-header {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  justify-content: space-between;
  font-size: 11px;
  margin-bottom: 10px;

  .pred-title {
    color: var(--color-text-secondary);
  }
  .pred-model-name {
    color: var(--color-cognition);
    font-weight: 600;
  }
}

.pred-content {
  display: flex;
  flex-wrap: wrap;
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
  color: var(--color-text-secondary);

  &.is-up {
    background: var(--color-up-bg);
    color: var(--color-up);
  }

  &.is-down {
    background: var(--color-down-bg);
    color: var(--color-down);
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
  min-width: 0;
  max-width: 100%;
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
      flex-shrink: 0;
      color: var(--color-text-secondary);
    }
    .value {
      min-width: 0;
      font-weight: 700;
      color: var(--color-text-primary);
    }
  }
}

.generic-wrapper {
  background: var(--color-bg-hover);
  border-radius: var(--radius-md);
  padding: 8px;
}

.json-code {
  margin: 0;
  font-size: 10px;
  font-family: var(--font-code);
  color: var(--color-success);
  white-space: pre-wrap;
  word-break: break-all;
}

.custom-scrollbar {
  :deep(.el-scrollbar__bar) {
    opacity: 0.5;
  }
}
</style>
