<template>
  <el-card class="funding-insight-card">
    <template #header>
      <div class="funding-header">
        <div>
          <span class="funding-title">资金费率与期现基差</span>
          <el-tag size="small" :type="provenanceTagType">{{ provenanceLabel }}</el-tag>
        </div>
        <el-button size="small" :loading="loading" @click="$emit('refresh')">刷新</el-button>
      </div>
    </template>

    <el-skeleton v-if="loading && !latest" :rows="3" animated />
    <el-alert
      v-else-if="error"
      title="资金费率数据加载失败"
      :description="error"
      type="error"
      show-icon
      :closable="false"
    />
    <el-empty v-else-if="!latest" description="暂无已观测资金费率样本" />
    <div v-else class="funding-content">
      <div class="funding-metrics">
        <div class="funding-metric">
          <span>当前费率</span>
          <strong :class="valueTone(latest.fundingRate)">{{
            percent(latest.fundingRate, 4)
          }}</strong>
          <small>每 {{ latest.fundingIntervalHours }} 小时</small>
        </div>
        <div class="funding-metric">
          <span>年化折算</span>
          <strong :class="valueTone(latest.annualizedRate)">{{
            percent(latest.annualizedRate, 2)
          }}</strong>
          <small>简单年化，不代表收益</small>
        </div>
        <div class="funding-metric">
          <span>期现基差</span>
          <strong :class="valueTone(latest.basisRate)">{{ percent(latest.basisRate, 3) }}</strong>
          <small>{{ number(latest.markPrice) }} / {{ number(latest.indexPrice) }}</small>
        </div>
        <div class="funding-metric">
          <span>下次结算</span>
          <strong>{{ timestamp(latest.nextFundingTime) }}</strong>
          <small>{{ latest.exchange }} · {{ latest.source }}</small>
        </div>
      </div>

      <VChart v-if="chartOption" class="funding-chart" :option="chartOption" autoresize />
      <div class="funding-footnote">
        数据来自后端小时事实，共
        {{ count }} 个样本；资金费率、基差和年化仅用于风险研判，不构成收益承诺。
      </div>
    </div>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import dayjs from 'dayjs'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { CanvasRenderer } from 'echarts/renderers'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import { parseFiniteNumber } from '@/utils/formatters'

use([CanvasRenderer, LineChart, GridComponent, LegendComponent, TooltipComponent])

const props = defineProps({
  latest: { type: Object, default: null },
  history: { type: Array, default: () => [] },
  count: { type: Number, default: 0 },
  provenance: { type: String, default: 'NO_SAMPLE' },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' }
})

defineEmits(['refresh'])

const { resolvedTheme } = useTheme()
const chartColors = computed(() => readChartTokens(resolvedTheme.value))

const provenanceLabel = computed(() =>
  props.provenance === 'OBSERVED' ? '已观测小时事实' : '暂无样本'
)
const provenanceTagType = computed(() => (props.provenance === 'OBSERVED' ? 'success' : 'info'))

const finite = parseFiniteNumber
const percentValue = (value) => {
  const numeric = finite(value)
  return numeric === null ? null : numeric * 100
}
const percent = (value, digits) => {
  const number = finite(value)
  return number === null ? '—' : `${(number * 100).toFixed(digits)}%`
}
const number = (value) => {
  const numeric = finite(value)
  return numeric === null
    ? '—'
    : new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 4 }).format(numeric)
}
const timestamp = (value) => {
  if (value === null || value === undefined || value === '') return '—'
  const parsed = dayjs(value)
  return parsed.isValid() ? parsed.format('MM-DD HH:mm') : '—'
}
const valueTone = (value) => {
  const numeric = finite(value)
  if (numeric === null || numeric === 0) return 'is-neutral'
  return numeric > 0 ? 'is-positive' : 'is-negative'
}

const chartOption = computed(() => {
  const rows = (Array.isArray(props.history) ? props.history : [])
    .filter(
      (row) =>
        row && row.bucketTime != null && row.bucketTime !== '' && dayjs(row.bucketTime).isValid()
    )
    .slice()
    .reverse()
  if (rows.length < 2) return null
  return {
    animation: false,
    tooltip: {
      trigger: 'axis',
      valueFormatter: (value) => (finite(value) === null ? '—' : `${finite(value).toFixed(4)}%`)
    },
    legend: {
      data: ['资金费率', '基差率'],
      textStyle: { color: chartColors.value['color-text-secondary'] }
    },
    grid: { left: 50, right: 24, top: 40, bottom: 32 },
    xAxis: {
      type: 'category',
      data: rows.map((row) => dayjs(row.bucketTime).format('MM-DD HH:mm')),
      axisLabel: { color: chartColors.value['color-text-tertiary'], hideOverlap: true }
    },
    yAxis: {
      type: 'value',
      axisLabel: { color: chartColors.value['color-text-tertiary'], formatter: '{value}%' },
      splitLine: { lineStyle: { color: chartColors.value['color-border-light'] } }
    },
    series: [
      {
        name: '资金费率',
        type: 'line',
        showSymbol: false,
        data: rows.map((row) => percentValue(row.fundingRate)),
        lineStyle: { color: chartColors.value['color-brand-500'] }
      },
      {
        name: '基差率',
        type: 'line',
        showSymbol: false,
        data: rows.map((row) => percentValue(row.basisRate)),
        lineStyle: { color: chartColors.value['color-warning'] }
      }
    ]
  }
})
</script>

<style scoped>
.funding-insight-card {
  margin-bottom: var(--space-5);
}
.funding-header,
.funding-header > div {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}
.funding-title {
  color: var(--color-text-primary);
  font-size: var(--font-size-lg);
  font-weight: 600;
}
.funding-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--space-3);
}
.funding-metric {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1px solid var(--color-border-subtle);
  border-radius: var(--radius-md);
  background: var(--color-surface-raised);
}
.funding-metric span,
.funding-metric small,
.funding-footnote {
  color: var(--color-text-secondary);
}
.funding-metric strong {
  overflow: hidden;
  color: var(--color-text-primary);
  font-size: var(--font-size-xl);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.funding-metric strong.is-positive {
  color: var(--color-market-up);
}
.funding-metric strong.is-negative {
  color: var(--color-market-down);
}
.funding-chart {
  height: 260px;
  margin-top: var(--space-4);
}
.funding-footnote {
  margin-top: var(--space-3);
  font-size: var(--font-size-xs);
}
@media (max-width: 1024px) {
  .funding-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 640px) {
  .funding-metrics {
    grid-template-columns: 1fr;
  }
}
</style>
