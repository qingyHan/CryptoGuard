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
        <p v-if="klineState.status !== 'valid'" role="status">
          {{
            klineState.status === 'empty'
              ? '暂无 K 线样本，不能据此判断行情。'
              : 'K 线证据格式、价格关系或时间顺序异常，暂不绘图。'
          }}
        </p>
        <p v-else-if="klineState.missingVolumeCount" role="status">
          {{ klineState.missingVolumeCount }} 条 K 线成交量未知，未按零成交量绘制。
        </p>
        <div class="kline-summary" v-if="klineSummary">
          <span class="symbol-text">{{ symbol }}</span>
          <span :class="klineSummary.change >= 0 ? 'text-up' : 'text-down'">
            区间幅度: {{ klineSummary.change >= 0 ? '+' : '' }}{{ klineSummary.change.toFixed(2) }}%
          </span>
          <span class="price-bounds"
            >最高: {{ formatQuotePrice(klineSummary.high) }} 最低:
            {{ formatQuotePrice(klineSummary.low) }}</span
          >
        </div>
        <VChart
          v-if="klineState.status === 'valid'"
          :option="klineOption"
          style="height: 320px; width: 100%"
          autoresize
          role="img"
          :aria-label="klineAriaLabel"
        />
      </div>

      <!-- 2. 盘口深度图 (ORDERBOOK_SNAPSHOT / ORDERBOOK_AREA) -->
      <div
        v-else-if="type === 'ORDERBOOK_AREA' || type === 'ORDERBOOK_SNAPSHOT'"
        class="chart-wrapper"
      >
        <div class="depth-provenance" role="status">
          <ProvenanceBadge :value="depthProvenance" />
          <span v-if="depthProvenance === 'SYNTHETIC'" class="synthetic-warning">
            当前盘口为系统合成数据，仅供示意，不代表真实挂单
          </span>
          <span v-else-if="depthProvenance === 'UNKNOWN'" class="synthetic-warning">
            盘口来源未声明，暂不作为真实观测使用
          </span>
        </div>
        <div class="depth-summary" v-if="depthSummary">
          <span class="summary-item"
            >中间价:
            <strong class="text-glow">{{ formatQuotePrice(depthSummary.midPrice) }}</strong></span
          >
          <span class="summary-item text-up">买盘总量: {{ depthSummary.bidTotal.toFixed(2) }}</span>
          <span class="summary-item text-down"
            >卖盘总量: {{ depthSummary.askTotal.toFixed(2) }}</span
          >
          <span class="summary-item" :class="depthSummary.imbalance >= 0 ? 'text-up' : 'text-down'">
            盘口倾斜度: {{ (depthSummary.imbalance * 100).toFixed(1) }}%
          </span>
        </div>
        <VChart
          :option="depthOption"
          style="height: 280px; width: 100%"
          autoresize
          role="img"
          :aria-label="depthAriaLabel"
        />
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
            <VChart :option="tradeRatioOption" style="height: 140px; width: 100%" autoresize />
          </div>

          <div class="burst-table-side">
            <div class="table-header">高频大单成交明细</div>
            <el-scrollbar max-height="240px">
              <table class="burst-table">
                <caption class="sr-only">
                  高频大单成交明细，买卖方向同时以文字和颜色表示
                </caption>
                <thead>
                  <tr>
                    <th scope="col">价格</th>
                    <th scope="col">数量</th>
                    <th scope="col">成交额({{ quoteCurrency }})</th>
                    <th scope="col">性质</th>
                    <th scope="col">时间</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="t in sortedTrades"
                    :key="tradeRowKey(t)"
                    :class="t.maker ? 'row-sell' : 'row-buy'"
                  >
                    <td class="font-mono">
                      {{ formatQuotePrice(t.price) }}
                    </td>
                    <td class="font-mono">{{ Number(t.qty).toFixed(4) }}</td>
                    <td class="font-mono">
                      {{ formatQuotePrice(Number(t.price) * Number(t.qty), 0) }}
                    </td>
                    <td>
                      <span class="badge" :class="t.maker ? 'sell' : 'buy'">{{
                        t.maker ? 'SELL' : 'BUY'
                      }}</span>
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
            <VChart :option="onChainGraphOption" style="height: 280px; width: 100%" autoresize />
          </div>

          <div class="flow-list">
            <div class="flow-header">大额转账详情</div>
            <el-scrollbar max-height="240px">
              <div class="flow-item" v-for="tx in onChainTransfers" :key="transferRowKey(tx)">
                <div class="flow-meta">
                  <span class="amount-tag font-bold text-glow"
                    >{{ tx.amount.toLocaleString() }} {{ tx.asset }}</span
                  >
                  <el-tag size="small" type="danger" v-if="tx.valueUsd > 1000000"
                    >超大额鲸鱼</el-tag
                  >
                  <span class="usd font-mono"
                    >${{
                      (tx.valueUsd || 0).toLocaleString(undefined, { maximumFractionDigits: 0 })
                    }}</span
                  >
                </div>
                <div class="flow-path">
                  <div class="address-box">
                    <span class="label">From:</span>
                    <span class="address" :title="tx.fromAddress">{{
                      formatAddress(tx.fromAddress)
                    }}</span>
                  </div>
                  <el-icon class="arrow-right"><Right /></el-icon>
                  <div class="address-box">
                    <span class="label">To:</span>
                    <span class="address" :title="tx.toAddress">{{
                      formatAddress(tx.toAddress)
                    }}</span>
                  </div>
                </div>
                <div class="flow-footer">
                  <span class="time font-mono">{{ formatDateTime(tx.blockTime) }}</span>
                  <span class="hash font-mono" :title="tx.txHash"
                    >Tx: {{ formatAddress(tx.txHash) }}</span
                  >
                </div>
              </div>
            </el-scrollbar>
          </div>
        </div>
      </div>

      <!-- 5. 反事实双轨对比图 (COUNTERFACTUAL_DOUBLE_TRACK) -->
      <div
        v-else-if="type === 'COUNTERFACTUAL_DOUBLE_TRACK' || type === 'SANDBOX_REPLAY'"
        class="chart-wrapper"
      >
        <div class="cf-alert-summary" v-if="sandboxNarrative">
          <div class="cf-narrative-box" v-html="parsedSandboxNarrative"></div>
        </div>
        <VChart :option="doubleTrackOption" style="height: 380px; width: 100%" autoresize />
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
import {
  GridComponent,
  TooltipComponent,
  LegendComponent,
  MarkLineComponent,
  MarkPointComponent,
  TitleComponent,
  AriaComponent
} from 'echarts/components'
import { Right } from '@element-plus/icons-vue'
import ProvenanceBadge from '@/components/ProvenanceBadge.vue'
import dayjs from 'dayjs'
import { devWarn } from '@/utils/devLog'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import { getDynamicViewMeta } from './dynamicViewRegistry'
import { buildKlineOption, buildKlineSummary, qualifyKlines } from './dynamicViewKline'
import { buildDepthOption, buildDepthSummary } from './dynamicViewOrderbook'
import {
  buildTradeRatioOption,
  buildTradeSummary,
  sortTradesByTimeDesc
} from './dynamicViewTradeBurst'
import { buildOnChainGraphOption, extractOnChainTransfers } from './dynamicViewOnChainFlow'
import {
  buildDoubleTrackOption,
  extractSandboxNarrative,
  renderSandboxNarrative
} from './dynamicViewCounterfactual'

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
  TitleComponent,
  AriaComponent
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

const { resolvedTheme } = useTheme()
const chartColors = computed(() => readChartTokens(resolvedTheme.value))

// 解析底层 JSON 数据源
const parsedData = computed(() => {
  if (!props.data) return {}
  try {
    return typeof props.data === 'string' ? JSON.parse(props.data) : props.data
  } catch (e) {
    devWarn('解析 DSL 看板数据源失败:', e)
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
const viewMeta = computed(() => getDynamicViewMeta(props.type))

const viewTypeName = computed(() => {
  return viewMeta.value.name
})

const viewTypeTagType = computed(() => {
  return viewMeta.value.tagType
})

const viewTypeClass = computed(() => {
  return viewMeta.value.className
})

// ══════════════════════════════════════════════════════════
// 1. K 线走势分析 (KLINE_TREND) 属性处理
// ══════════════════════════════════════════════════════════
const klineState = computed(() => qualifyKlines(parsedData.value))
const klineSummary = computed(() => {
  return buildKlineSummary(parsedData.value)
})

const klineOption = computed(() => {
  return withAccessibleAria(buildKlineOption(parsedData.value, chartColors.value))
})

const klineAriaLabel = computed(() => {
  if (!klineSummary.value) return `${props.symbol} K 线图，暂无有效数据`
  return `${props.symbol} K 线图，区间涨跌 ${klineSummary.value.change.toFixed(2)}%，最高 ${formatQuotePrice(klineSummary.value.high)}，最低 ${formatQuotePrice(klineSummary.value.low)}`
})

// ══════════════════════════════════════════════════════════
// 2. 盘口深度 (ORDERBOOK_AREA) 属性处理
// ══════════════════════════════════════════════════════════
const depthSummary = computed(() => {
  return buildDepthSummary(parsedData.value)
})

const depthProvenance = computed(() => {
  const data = parsedData.value || {}
  if (data.synthetic === true) return 'SYNTHETIC'
  const value = String(data.provenance || '').toUpperCase()
  return ['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN'].includes(value) ? value : 'UNKNOWN'
})

const depthOption = computed(() => {
  return withAccessibleAria(buildDepthOption(parsedData.value, chartColors.value))
})

const depthAriaLabel = computed(() => {
  if (!depthSummary.value) return `${props.symbol} 盘口深度图，暂无有效数据`
  return `${props.symbol} 盘口深度图，中间价 ${formatQuotePrice(depthSummary.value.midPrice)}，买盘总量 ${depthSummary.value.bidTotal.toFixed(2)}，卖盘总量 ${depthSummary.value.askTotal.toFixed(2)}`
})

// ══════════════════════════════════════════════════════════
// 3. 成交脉冲 (TRADE_BURST) 属性处理
// ══════════════════════════════════════════════════════════
const sortedTrades = computed(() => {
  return sortTradesByTimeDesc(parsedData.value)
})

const tradeSummary = computed(() => {
  return buildTradeSummary(parsedData.value)
})

const tradeRatioOption = computed(() => {
  return buildTradeRatioOption(tradeSummary.value, chartColors.value)
})

// ══════════════════════════════════════════════════════════
// 4. 巨鲸链上转移 (ONCHAIN_FLOW) 属性处理
// ══════════════════════════════════════════════════════════
const onChainTransfers = computed(() => {
  return extractOnChainTransfers(parsedData.value)
})

const onChainGraphOption = computed(() => {
  return buildOnChainGraphOption(parsedData.value, chartColors.value)
})

// ══════════════════════════════════════════════════════════
// 5. 反事实双轨对比 (COUNTERFACTUAL_DOUBLE_TRACK) 属性处理
// ══════════════════════════════════════════════════════════
const sandboxNarrative = computed(() => extractSandboxNarrative(parsedData.value))
const parsedSandboxNarrative = computed(() => {
  return renderSandboxNarrative(sandboxNarrative.value)
})

const doubleTrackOption = computed(() => {
  return buildDoubleTrackOption(parsedData.value, chartColors.value)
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

const quoteCurrency = computed(() => {
  const normalized = String(props.symbol || '')
    .toUpperCase()
    .replace('/', '-')
    .replace('_', '-')
  if (normalized.includes('-')) return normalized.split('-').filter(Boolean).at(-1) || 'QUOTE'
  return (
    ['USDT', 'USDC', 'USD', 'BTC', 'ETH'].find((quote) => normalized.endsWith(quote)) || 'QUOTE'
  )
})

const formatQuotePrice = (value, maximumFractionDigits = 2) => {
  const number = Number(value)
  if (!Number.isFinite(number)) return `- ${quoteCurrency.value}`
  return `${number.toLocaleString(undefined, {
    minimumFractionDigits: Math.min(2, maximumFractionDigits),
    maximumFractionDigits
  })} ${quoteCurrency.value}`
}

const tradeRowKey = (trade) =>
  trade?.tradeId ??
  trade?.id ??
  `${trade?.time ?? 'unknown'}:${trade?.price ?? 'na'}:${trade?.qty ?? 'na'}:${Boolean(trade?.maker)}`

const transferRowKey = (transfer) =>
  transfer?.txHash ??
  transfer?.id ??
  `${transfer?.blockTime ?? 'unknown'}:${transfer?.fromAddress ?? ''}:${transfer?.toAddress ?? ''}:${transfer?.amount ?? ''}`

const withAccessibleAria = (option) => ({
  ...(option || {}),
  aria: { enabled: true, decal: { show: true } }
})
</script>

<style scoped lang="scss">
.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.dynamic-view-container {
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-xl);
  overflow: hidden;
  margin: 12px 0;
  box-shadow: var(--shadow-xs);
  transition: all var(--duration-slow) cubic-bezier(0.4, 0, 0.2, 1);

  &:hover {
    border-color: var(--color-border-strong);
  }
}

.view-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: var(--color-bg-hover);
  border-bottom: 1px solid var(--color-border-light);
  padding: 8px 16px;

  .title-wrapper {
    display: flex;
    align-items: center;
    gap: 8px;

    .pulse-dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: var(--color-text-tertiary);

      &.kline-trend {
        background: var(--color-up);
      }
      &.orderbook-area {
        background: var(--color-warning);
      }
      &.trade-burst {
        background: var(--color-down);
      }
      &.onchain-flow {
        background: var(--color-brand-500);
      }
      &.counterfactual-double-track {
        background: var(--color-cognition);
      }
    }

    .view-title {
      font-size: 13px;
      font-weight: 700;
      color: var(--color-text-primary);
    }
  }
}

.view-body {
  padding: 12px;
}

.chart-wrapper {
  position: relative;
}

.depth-provenance {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.synthetic-warning {
  color: var(--color-warning-hover);
  font-size: 11px;
}

.kline-summary {
  display: flex;
  gap: 12px;
  font-size: 11px;
  color: var(--color-text-tertiary);
  margin-bottom: 8px;
  padding: 4px 8px;
  background: var(--color-bg-hover);
  border-radius: var(--radius-md);

  .symbol-text {
    font-weight: 700;
    color: var(--color-text-primary);
  }
}

.depth-summary {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--color-text-tertiary);
  margin-bottom: 8px;
  padding: 4px 8px;
  background: var(--color-bg-hover);
  border-radius: var(--radius-md);

  .summary-item {
    font-family: var(--font-mono);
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
      background: var(--color-bg-hover);
      border: 1px solid var(--color-border-light);
      border-radius: var(--radius-lg);
      padding: 8px;
      display: flex;
      flex-direction: column;

      .label {
        font-size: 10px;
        color: var(--color-text-secondary);
      }
      .value {
        font-size: 14px;
        font-weight: 700;
        font-family: var(--font-mono);
      }
      .pct {
        font-size: 9px;
        color: var(--color-text-tertiary);
      }
    }
  }

  .burst-table-side {
    display: flex;
    flex-direction: column;

    .table-header {
      font-size: 11px;
      font-weight: 700;
      color: var(--color-text-tertiary);
      margin-bottom: 6px;
    }

    .burst-table {
      width: 100%;
      border-collapse: collapse;
      font-size: 11px;

      th {
        text-align: left;
        color: var(--color-text-secondary);
        padding: 4px 8px;
        background: var(--color-bg-hover);
        border-bottom: 1px solid var(--color-border-base);
        font-weight: 600;
      }

      td {
        padding: 6px 8px;
        border-bottom: 1px solid var(--color-border-light);
      }

      tr.row-buy td {
        background: var(--color-up-bg);
      }
      tr.row-sell td {
        background: var(--color-down-bg);
      }

      .badge {
        padding: 1px 4px;
        border-radius: 4px;
        font-size: 9px;
        font-weight: 700;

        &.buy {
          background: var(--color-up-bg);
          color: var(--color-up);
        }
        &.sell {
          background: var(--color-down-bg);
          color: var(--color-down);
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
      color: var(--color-text-tertiary);
      margin-bottom: 6px;
    }

    .flow-item {
      background: var(--color-bg-hover);
      border: 1px solid var(--color-border-light);
      border-radius: var(--radius-lg);
      padding: 8px;
      margin-bottom: 6px;
      display: flex;
      flex-direction: column;
      gap: 4px;

      &:hover {
        border-color: var(--color-border-focus);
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
          color: var(--color-text-secondary);
        }
      }

      .flow-path {
        display: flex;
        align-items: center;
        gap: 6px;
        background: var(--color-bg-card);
        padding: 4px 6px;
        border-radius: 4px;

        .address-box {
          display: flex;
          flex-direction: column;
          flex: 1;

          .label {
            font-size: 8px;
            color: var(--color-text-secondary);
          }
          .address {
            font-size: 10px;
            font-family: var(--font-mono);
            color: var(--color-text-primary);
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
          }
        }

        .arrow-right {
          font-size: 12px;
          color: var(--color-text-secondary);
        }
      }

      .flow-footer {
        display: flex;
        justify-content: space-between;
        font-size: 9px;
        color: var(--color-text-secondary);
      }
    }
  }
}

/* 反事实沙箱样式 */
.cf-alert-summary {
  background: var(--color-cognition-bg);
  border: 1px dashed var(--color-cognition-border);
  border-radius: var(--radius-lg);
  padding: 10px 14px;
  margin-bottom: 12px;

  :deep(.cf-narrative-title) {
    font-size: 12px;
    font-weight: 700;
    color: var(--color-cognition);
    margin: 0 0 6px 0;
    display: flex;
    align-items: center;
    gap: 4px;
  }

  :deep(li) {
    font-size: 11px;
    color: var(--color-text-secondary);
    margin-bottom: 4px;
    list-style-type: none;
    padding-left: 12px;
    position: relative;
    line-height: 1.4;

    &::before {
      content: '•';
      position: absolute;
      left: 0;
      color: var(--color-cognition);
    }
  }

  :deep(.cf-code) {
    background: var(--color-bg-hover);
    border: 1px solid var(--color-border-light);
    border-radius: 4px;
    padding: 1px 4px;
    color: var(--color-cognition);
    font-size: 10px;
  }
}

/* 通用 JSON */
.fallback-json-box {
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 8px;

  .json-code {
    margin: 0;
    font-size: 10px;
    font-family: var(--font-code);
    color: var(--color-text-tertiary);
    line-height: 1.3;
  }
}

// 辅助样式
.text-up {
  color: var(--color-up);
}
.text-down {
  color: var(--color-down);
}
.text-muted {
  color: var(--color-text-secondary);
}
.font-mono {
  font-family: var(--font-mono);
}
.font-bold {
  font-weight: 700;
}
.text-glow {
  color: var(--color-cognition);
}
.font-bold.text-glow {
  color: var(--color-cognition);
}
</style>
