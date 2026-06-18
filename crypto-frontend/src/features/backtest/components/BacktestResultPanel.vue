<template>
  <div class="backtest-result-panel">
    <el-card v-if="result" shadow="hover">
      <template #header>
        <div class="card-header">
          <span class="card-title">{{ title }}</span>
          <div class="header-tags">
            <el-tag v-if="currentRunId" size="small" type="info">
              Run {{ currentRunId.slice(0, 8) }}
            </el-tag>
            <el-tag :type="result.totalReturn >= 0 ? 'success' : 'danger'">
              {{ result.totalReturn >= 0 ? '盈利' : '亏损' }}
            </el-tag>
          </div>
        </div>
      </template>

      <el-row :gutter="16">
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">总收益率</div>
            <div class="stat-value" :class="result.totalReturn >= 0 ? 'up' : 'down'">
              {{ formatPercent(result.totalReturn) }}
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">最终资金</div>
            <div class="stat-value">${{ formatNumber(result.finalCapital) }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">交易次数</div>
            <div class="stat-value">{{ result.totalTrades }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">胜率</div>
            <div class="stat-value">{{ formatPercent(result.winRate) }}</div>
          </div>
        </el-col>
      </el-row>

      <el-row :gutter="16" style="margin-top: 16px">
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">最大回撤</div>
            <div class="stat-value down">{{ formatPercent(result.maxDrawdown) }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">夏普比率</div>
            <div class="stat-value">{{ result.sharpeRatio?.toFixed(2) || '-' }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">盈利交易</div>
            <div class="stat-value up">{{ result.winningTrades }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">亏损交易</div>
            <div class="stat-value down">{{ result.losingTrades }}</div>
          </div>
        </el-col>
      </el-row>

      <el-row :gutter="16" style="margin-top: 16px">
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">Sortino</div>
            <div class="stat-value">{{ result.sortinoRatio?.toFixed(2) || '-' }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">Calmar</div>
            <div class="stat-value">{{ result.calmarRatio?.toFixed(2) || '-' }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">Profit Factor</div>
            <div class="stat-value">{{ result.profitFactor?.toFixed(2) || '-' }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">交易成本</div>
            <div class="stat-value">
              ${{ formatNumber((result.totalFees || 0) + (result.totalSlippage || 0)) }}
            </div>
          </div>
        </el-col>
      </el-row>
    </el-card>

    <el-card v-if="result" shadow="hover" style="margin-top: 16px">
      <template #header>
        <div class="card-header">
          <span class="card-title">收益曲线</span>
        </div>
      </template>
      <div ref="chartRef" style="height: 300px" />
    </el-card>

    <el-card v-if="result?.trades?.length" shadow="hover" style="margin-top: 16px">
      <template #header>
        <div class="card-header">
          <span class="card-title">交易记录</span>
          <span class="trade-count">共 {{ result.trades.length }} 笔交易</span>
        </div>
      </template>
      <el-table
        :data="result.trades"
        stripe
        height="400"
        style="width: 100%"
        :header-cell-style="{ background: '#f8fafc', color: '#64748b' }"
      >
        <el-table-column prop="timestamp" label="交易时间" width="180">
          <template #default="{ row }">
            <span style="color: #475569">{{ formatTime(row.timestamp) }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="type" label="方向" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="row.type === 'BUY' ? 'success' : 'danger'" effect="light" round>
              {{ row.type === 'BUY' ? '买入' : '卖出' }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column prop="price" label="成交价" width="140" align="right">
          <template #default="{ row }">
            <span style="font-family: monospace; font-weight: 600">
              ${{ formatPrice(row.price) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column prop="quantity" label="数量" width="120" align="right">
          <template #default="{ row }">
            <span style="font-family: monospace">{{ formatQuantity(row.quantity) }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="profit" label="盈亏" width="140" align="right">
          <template #default="{ row }">
            <span
              v-if="row.type === 'SELL'"
              :style="{
                color: row.profit > 0 ? '#10b981' : row.profit < 0 ? '#ef4444' : '#94a3b8',
                fontWeight: 'bold',
                fontFamily: 'monospace'
              }"
            >
              {{ row.profit > 0 ? '+' : '' }}{{ formatNumber(row.profit) }}
            </span>
            <span v-else style="color: #cbd5e1">-</span>
          </template>
        </el-table-column>

        <el-table-column prop="signal" label="交易信号">
          <template #default="{ row }">
            <span style="font-size: 12px; color: #64748b">{{ row.signal || '策略触发' }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card v-if="!result" shadow="hover" class="empty-state">
      <el-empty :description="emptyDescription">
        <template #image>
          <el-icon :size="80" color="#94a3b8">
            <TrendCharts />
          </el-icon>
        </template>
      </el-empty>
    </el-card>
  </div>
</template>

<script setup>
import { nextTick, watch } from 'vue'
import { TrendCharts } from '@element-plus/icons-vue'
import { graphic, use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import {
  TitleComponent,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  MarkLineComponent
} from 'echarts/components'
import { formatDateTime } from '@/utils/datetime'
import { formatPrice, formatNumber } from '@/utils/formatters'
import { useECharts } from '@/composables/useECharts'

use([
  CanvasRenderer,
  LineChart,
  TitleComponent,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  MarkLineComponent
])

const props = defineProps({
  result: {
    type: Object,
    default: null
  },
  currentRunId: {
    type: String,
    default: ''
  },
  initialCapital: {
    type: Number,
    default: 10000
  },
  title: {
    type: String,
    default: '回测结果统计'
  },
  emptyDescription: {
    type: String,
    default: '配置参数后点击开始回测'
  }
})

const { chartRef, setOption } = useECharts()

const formatPercent = (val) => {
  if (val === null || val === undefined) return '-'
  return Number(val).toFixed(2) + '%'
}

const formatQuantity = (val) => {
  if (val === null || val === undefined) return '-'
  return Number(val).toFixed(4)
}

const formatTime = (val) => {
  return formatDateTime(val, { showDate: true, showSeconds: true })
}

const renderEquityChart = () => {
  if (!chartRef.value || !props.result?.equityCurve) return

  const equityCurve = props.result.equityCurve || []
  const times = equityCurve.map((point, i) => {
    if (point && point.timestamp) {
      return formatTime(point.timestamp)
    }
    return `T+${i}`
  })
  const equityValues = equityCurve.map((point) => {
    if (point && point.equity !== undefined && point.equity !== null) {
      return Number(point.equity)
    }
    return Number(point || 0)
  })

  setOption({
    title: {
      text: '资金权益曲线',
      left: 'center',
      textStyle: { fontSize: 14, color: '#64748b' }
    },
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(255, 255, 255, 0.95)',
      borderColor: '#e2e8f0',
      textStyle: { color: '#1e293b' },
      formatter: (params) => {
        const p = params[0]
        const val = Number(p.value)
        const profit = val - props.initialCapital
        const profitRate = ((profit / props.initialCapital) * 100).toFixed(2)
        const color = profit >= 0 ? '#10b981' : '#ef4444'

        return `
          <div style="font-weight:bold; margin-bottom:4px">${p.axisValue}</div>
          <div>总资产: <b>$${val.toLocaleString()}</b></div>
          <div style="color:${color}">
            盈亏: ${profit >= 0 ? '+' : ''}${profit.toLocaleString()} (${profitRate}%)
          </div>
        `
      }
    },
    grid: { left: '3%', right: '4%', bottom: '3%', top: '15%', containLabel: true },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: times,
      axisLine: { lineStyle: { color: '#cbd5e1' } }
    },
    yAxis: {
      type: 'value',
      name: '资金 ($)',
      scale: true,
      splitLine: { lineStyle: { type: 'dashed' } },
      axisLabel: {
        formatter: (val) => (val >= 1000 ? (val / 1000).toFixed(1) + 'K' : val)
      }
    },
    series: [
      {
        name: '资金曲线',
        type: 'line',
        smooth: true,
        symbol: 'none',
        data: equityValues,
        lineStyle: {
          color: '#3b82f6',
          width: 3,
          shadowColor: 'rgba(59, 130, 246, 0.5)',
          shadowBlur: 10
        },
        areaStyle: {
          color: new graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(59, 130, 246, 0.2)' },
            { offset: 1, color: 'rgba(59, 130, 246, 0.01)' }
          ])
        },
        markLine: {
          symbol: ['none', 'none'],
          label: { show: true, position: 'end', formatter: '初始资金' },
          data: [{ yAxis: props.initialCapital }],
          lineStyle: { color: '#94a3b8', type: 'dashed', width: 1 }
        }
      }
    ]
  })
}

// [M-W5] 大对象 result 用 deep+immediate watch 会把图表渲染开销叠加到每次更新；
// 节流到 150ms，保留响应性的同时显著降低多次微更新触发的 setOption 抖动。
let renderTimer = null
const throttledRender = () => {
  if (renderTimer) return
  renderTimer = setTimeout(() => {
    renderTimer = null
    nextTick(renderEquityChart)
  }, 150)
}
watch(() => [props.result, props.initialCapital], throttledRender, { deep: true, immediate: true })
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.header-tags {
  display: flex;
  align-items: center;
  gap: 8px;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: #1e293b;
}

.trade-count {
  font-size: 13px;
  color: #64748b;
}

.stat-card {
  text-align: center;
  padding: 16px;
  background: #f8fafc;
  border-radius: 8px;
}

.stat-label {
  font-size: 13px;
  color: #64748b;
  margin-bottom: 8px;
}

.stat-value {
  font-size: 24px;
  font-weight: 700;
  color: #1e293b;
}

.stat-value.up {
  color: #10b981;
}

.stat-value.down {
  color: #ef4444;
}

.empty-state {
  min-height: 400px;
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
