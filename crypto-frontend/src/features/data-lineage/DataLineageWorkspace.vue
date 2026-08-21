<template>
  <PageShell>
    <template #actions>
      <el-radio-group v-model="layoutMode" size="default">
        <el-radio-button value="graph">拓扑图</el-radio-button>
        <el-radio-button value="sankey">桑基图</el-radio-button>
      </el-radio-group>
      <el-button :icon="Refresh" :loading="loading" @click="fetchLineage"> 刷新 </el-button>
    </template>

    <el-card>
      <div v-if="loadError" class="load-error">
        <el-alert :title="loadError" type="error" :closable="false" show-icon />
        <el-button class="retry-button" @click="fetchLineage"> 重试 </el-button>
      </div>
      <div
        v-else-if="loading && nodes.length === 0"
        class="loading-placeholder"
        v-loading="true"
        element-loading-text="加载血缘数据…"
      />

      <div v-if="loadWarning" class="load-warning" role="status">{{ loadWarning }}</div>

      <div v-if="!loadError && nodes.length > 0" class="runtime-summary">
        <div class="summary-card">
          <span class="summary-label">节点</span>
          <strong>{{ lineageSummary.total }}</strong>
        </div>
        <div class="summary-card healthy">
          <span class="summary-label">健康</span>
          <strong>{{ lineageSummary.healthy }}</strong>
        </div>
        <div class="summary-card warning">
          <span class="summary-label">退化</span>
          <strong>{{ lineageSummary.degraded }}</strong>
        </div>
        <div class="summary-card risk">
          <span class="summary-label">风险</span>
          <strong>{{ lineageSummary.risky }}</strong>
        </div>
      </div>

      <VChart
        v-if="!loadError && nodes.length > 0"
        :key="layoutMode"
        class="lineage-chart"
        :option="chartOption"
        :not-merge="true"
        autoresize
      />

      <el-empty
        v-if="!loadError && !loading && nodes.length === 0"
        description="当前没有可展示的数据血缘节点"
      />

      <div v-if="!loadError && nodes.length > 0" class="node-index" aria-label="数据血缘节点清单">
        <span class="node-index-title">节点清单</span>
        <span v-for="node in nodes" :key="node.id || node.name" class="node-chip">
          {{ node.name }}
        </span>
      </div>

      <div v-if="!loadError && riskyNodes.length > 0" class="risk-strip">
        <span class="risk-strip-title">运行态风险节点</span>
        <span
          v-for="node in riskyNodes"
          :key="node.name"
          class="risk-chip"
          :style="{ '--status-color': statusColor(node.status) }"
        >
          {{ node.name }} · {{ formatStatus(node.status) }}
        </span>
      </div>

      <div class="legend">
        <span class="legend-item"> <span class="dot source" /> 数据源 </span>
        <span class="legend-item"> <span class="dot ods" /> ODS 层 </span>
        <span class="legend-item"> <span class="dot dwd" /> DWD 层 </span>
        <span class="legend-item"> <span class="dot dws" /> DWS 层 </span>
        <span class="legend-item"> <span class="dot ads" /> ADS 层 </span>
        <span class="legend-item"> <span class="dot api" /> API 服务 </span>
        <span class="legend-item"> <span class="status-dot running" /> 运行 / 推断正常 </span>
        <span class="legend-item">
          <span class="status-dot degraded" /> 退化 / 检查点或 freshness 异常
        </span>
        <span class="legend-item"> <span class="status-dot risk" /> 缺失 / stale / 失败 </span>
        <span class="legend-item"> <span class="status-dot idle" /> 低频或空闲支路 </span>
      </div>
    </el-card>
  </PageShell>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import VChart from 'vue-echarts'
import { Refresh } from '@element-plus/icons-vue'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { GraphChart, SankeyChart } from 'echarts/charts'
import { TooltipComponent, LegendComponent } from 'echarts/components'
import { PageShell } from '@/components/layout'
import { getLineageLinks, getLineageNodes } from '@/api/dataLineage'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import { formatDateTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'

use([CanvasRenderer, GraphChart, SankeyChart, TooltipComponent, LegendComponent])

const layoutMode = ref('graph')
const loading = ref(false)
const loadError = ref('')
const loadWarning = ref('')
const nodes = ref([])
const links = ref([])

const { resolvedTheme } = useTheme()
const chartColors = computed(() => readChartTokens(resolvedTheme.value))
const layerColors = computed(() => ({
  source: chartColors.value['color-info'],
  ods: chartColors.value['color-brand-500'],
  dwd: chartColors.value['color-warning'],
  dws: chartColors.value['color-down'],
  ads: chartColors.value['color-cognition'],
  api: chartColors.value['color-up']
}))
const statusColors = computed(() => ({
  RUNNING: chartColors.value['color-up'],
  INFERRED: chartColors.value['color-up'],
  IDLE: chartColors.value['color-text-tertiary'],
  UNOBSERVED: chartColors.value['color-text-tertiary'],
  DEGRADED: chartColors.value['color-warning'],
  STARTING: chartColors.value['color-info'],
  STALE: chartColors.value['color-down'],
  FAILED: chartColors.value['color-down'],
  MISSING: chartColors.value['color-down'],
  STOPPED: chartColors.value['color-text-secondary'],
  ERROR: chartColors.value['color-down'],
  DISCONNECTED: chartColors.value['color-down'],
  UNKNOWN: chartColors.value['color-text-secondary']
}))

const RISK_STATUSES = new Set(['STALE', 'FAILED', 'MISSING', 'STOPPED', 'ERROR', 'DISCONNECTED'])
const ATTENTION_STATUSES = new Set(['DEGRADED', 'STARTING'])
const ACTIONABLE_STATUSES = new Set([...ATTENTION_STATUSES, ...RISK_STATUSES])

function unwrapList(response) {
  if (Array.isArray(response)) {
    return response
  }
  return Array.isArray(response?.data) ? response.data : []
}

async function fetchLineage() {
  loading.value = true
  loadError.value = ''
  loadWarning.value = ''
  const [nodesResult, linksResult] = await Promise.allSettled([
    getLineageNodes(),
    getLineageLinks()
  ])

  if (nodesResult.status === 'rejected') {
    nodes.value = []
    links.value = []
    loadError.value = nodesResult.reason?.message || '加载血缘节点失败'
    devError('加载数据血缘节点失败:', nodesResult.reason)
  } else {
    nodes.value = unwrapList(nodesResult.value)
    if (linksResult.status === 'fulfilled') {
      links.value = unwrapList(linksResult.value)
    } else {
      links.value = []
      loadWarning.value = '血缘链路暂不可用，当前仅展示节点运行状态。'
      devError('加载数据血缘链路失败:', linksResult.reason)
    }
  }
  if (linksResult.status === 'rejected' && nodesResult.status === 'rejected') {
    devError('加载数据血缘链路失败:', linksResult.reason)
  }
  loading.value = false
}

onMounted(fetchLineage)

function statusColor(status) {
  const normalized = String(status || 'UNKNOWN').toUpperCase()
  return statusColors.value[normalized] || statusColors.value.UNKNOWN
}

function formatStatus(status) {
  const normalized = String(status || 'UNKNOWN').toUpperCase()
  switch (normalized) {
    case 'RUNNING':
      return '运行中'
    case 'INFERRED':
      return '推断正常'
    case 'IDLE':
      return '低频空闲'
    case 'DEGRADED':
      return '退化'
    case 'STALE':
      return '数据滞后'
    case 'FAILED':
      return '失败'
    case 'MISSING':
      return '缺失'
    case 'STOPPED':
      return '未运行'
    default:
      return normalized
  }
}

function formatTime(timestamp) {
  if (!timestamp || Number(timestamp) <= 0) {
    return 'N/A'
  }
  return formatDateTime(Number(timestamp), { showDate: true, showSeconds: true, fallback: 'N/A' })
}

function escapeHtml(value) {
  return String(value ?? '').replace(
    /[&<>'"]/g,
    (character) =>
      ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;' })[character]
  )
}

function riskRank(status) {
  switch (String(status || 'UNKNOWN').toUpperCase()) {
    case 'FAILED':
    case 'MISSING':
    case 'ERROR':
      return 5
    case 'STALE':
    case 'STOPPED':
    case 'DISCONNECTED':
      return 4
    case 'DEGRADED':
    case 'STARTING':
      return 3
    case 'IDLE':
    case 'UNOBSERVED':
      return 2
    case 'INFERRED':
      return 1
    default:
      return 0
  }
}

const lineageSummary = computed(() => {
  const counts = nodes.value.reduce(
    (acc, node) => {
      const status = String(node.status || 'UNKNOWN').toUpperCase()
      acc.total += 1
      if (status === 'RUNNING' || status === 'INFERRED' || status === 'IDLE') {
        acc.healthy += 1
      } else if (ATTENTION_STATUSES.has(status)) {
        acc.degraded += 1
      } else if (RISK_STATUSES.has(status)) {
        acc.risky += 1
      }
      return acc
    },
    { total: 0, healthy: 0, degraded: 0, risky: 0 }
  )
  return counts
})

const riskyNodes = computed(() =>
  nodes.value
    .filter((node) => ACTIONABLE_STATUSES.has(String(node.status || 'UNKNOWN').toUpperCase()))
    .sort((left, right) => riskRank(right.status) - riskRank(left.status))
    .slice(0, 8)
)

const nodeReferences = computed(() => {
  const graphIds = new Map()
  const sankeyNames = new Map()
  nodes.value.forEach((node) => {
    const name = String(node.name || node.id || '')
    const id = String(node.id || name)
    if (id) {
      graphIds.set(id, id)
      sankeyNames.set(id, name)
    }
    if (name) {
      graphIds.set(name, id)
      sankeyNames.set(name, name)
    }
  })
  return { graphIds, sankeyNames }
})

function normalizeLinkReference(reference, referenceMap) {
  const value = String(reference ?? '')
  return referenceMap.get(value) || value
}

// ── Graph layout ──
const graphData = computed(() => {
  const categoryNames = Object.keys(layerColors.value)
  const layerGroups = nodes.value.reduce((acc, node) => {
    const layer = Number(node.layer ?? 0)
    if (!acc[layer]) {
      acc[layer] = []
    }
    acc[layer].push(node)
    return acc
  }, {})

  return nodes.value.map((node) => {
    const layer = Number(node.layer ?? 0)
    const nodesInLayer = layerGroups[layer] || []
    const indexInLayer = nodesInLayer.indexOf(node)
    return {
      ...node,
      id: String(node.id || node.name),
      category: Math.max(0, categoryNames.indexOf(node.category)),
      x: 80 + layer * 160,
      y: 60 + indexInLayer * 80,
      symbol: 'roundRect',
      symbolSize: [124, 44],
      itemStyle: {
        color: layerColors.value[node.category] || chartColors.value['color-text-secondary'],
        borderColor: statusColor(node.status),
        borderWidth: 2,
        shadowBlur: 8,
        shadowColor: chartColors.value['color-border-base'],
        opacity: String(node.status || '').toUpperCase() === 'IDLE' ? 0.65 : 1
      }
    }
  })
})

const graphOption = computed(() => ({
  // Runtime lineage is an operational view: render immediately and avoid a long default fade
  // that can temporarily hide status colors after switching layouts.
  animation: false,
  tooltip: {
    trigger: 'item',
    formatter: (params) => {
      if (params.dataType === 'edge') {
        return [
          `<b>${escapeHtml(params.data.source)} → ${escapeHtml(params.data.target)}</b>`,
          `状态: ${escapeHtml(formatStatus(params.data.status))}`,
          params.data.protocol ? `链路: ${escapeHtml(params.data.protocol)}` : '',
          params.data.description ? `说明: ${escapeHtml(params.data.description)}` : ''
        ]
          .filter(Boolean)
          .join('<br/>')
      }
      return [
        `<b>${escapeHtml(params.data.name)}</b>`,
        `层级: ${escapeHtml(params.data.category)}`,
        `状态: ${escapeHtml(formatStatus(params.data.status))}`,
        params.data.required ? '必需节点: 是' : '必需节点: 否',
        params.data.lastSeenTime ? `最近活动: ${formatTime(params.data.lastSeenTime)}` : '',
        typeof params.data.lagSeconds === 'number' ? `滞后: ${params.data.lagSeconds}s` : '',
        params.data.throughputPerSecond
          ? `吞吐: ${Number(params.data.throughputPerSecond).toFixed(2)}/s`
          : '',
        params.data.reason ? `说明: ${escapeHtml(params.data.reason)}` : ''
      ]
        .filter(Boolean)
        .join('<br/>')
    }
  },
  series: [
    {
      type: 'graph',
      layout: 'none',
      roam: true,
      label: {
        show: true,
        fontSize: 11,
        fontWeight: 600,
        color: chartColors.value['color-text-inverse'],
        formatter: '{b}'
      },
      edgeSymbol: ['none', 'arrow'],
      edgeSymbolSize: [0, 8],
      lineStyle: {
        color: chartColors.value['color-border-strong'],
        width: 1.5,
        curveness: 0.2,
        opacity: 0.7
      },
      emphasis: {
        focus: 'adjacency',
        lineStyle: { width: 3, opacity: 1 }
      },
      categories: Object.entries(layerColors.value).map(([name, color]) => ({
        name,
        itemStyle: { color }
      })),
      data: graphData.value,
      links: links.value.map((l) => ({
        ...l,
        source: normalizeLinkReference(l.source, nodeReferences.value.graphIds),
        target: normalizeLinkReference(l.target, nodeReferences.value.graphIds),
        lineStyle: {
          color: statusColor(l.status),
          width: String(l.status || '').toUpperCase() === 'RUNNING' ? 2.5 : 1.8,
          opacity: String(l.status || '').toUpperCase() === 'IDLE' ? 0.35 : 0.75
        }
      }))
    }
  ]
}))

// ── Sankey layout ──
const sankeyOption = computed(() => ({
  animation: false,
  tooltip: {
    trigger: 'item',
    formatter: (params) => {
      if (params.dataType === 'edge') {
        return `${escapeHtml(params.data.source)} → ${escapeHtml(params.data.target)}<br/>数据流`
      }
      return `<b>${escapeHtml(params.name)}</b>`
    }
  },
  series: [
    {
      type: 'sankey',
      layout: 'none',
      emphasis: { focus: 'adjacency' },
      nodeAlign: 'left',
      layoutIterations: 0,
      data: nodes.value.map((n) => ({
        name: n.name,
        depth: Number(n.layer ?? 0),
        itemStyle: {
          color: layerColors.value[n.category] || chartColors.value['color-text-secondary'],
          borderColor: statusColor(n.status),
          borderWidth: 2
        }
      })),
      links: links.value.map((l) => ({
        source: normalizeLinkReference(l.source, nodeReferences.value.sankeyNames),
        target: normalizeLinkReference(l.target, nodeReferences.value.sankeyNames),
        value: 1,
        lineStyle: {
          color: statusColor(l.status),
          opacity: String(l.status || '').toUpperCase() === 'IDLE' ? 0.25 : 0.45
        }
      })),
      label: { fontSize: 10, color: chartColors.value['color-text-primary'] }
    }
  ]
}))

const chartOption = computed(() =>
  layoutMode.value === 'graph' ? graphOption.value : sankeyOption.value
)
</script>

<style scoped>
/* 顶部由 PageShell + #actions 统一；标题图表/布局切换已移上去 */

.lineage-chart {
  width: 100%;
  height: 500px;
}

.loading-placeholder {
  height: 500px;
}

.retry-button {
  margin-top: var(--space-3);
}

.load-warning {
  margin-bottom: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid color-mix(in srgb, var(--color-warning) 35%, var(--color-border-base));
  border-radius: var(--radius-lg);
  background: var(--color-warning-bg);
  color: var(--color-warning-hover);
  font-size: var(--text-sm);
}

.node-index {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin: 10px 0 14px;
}

.node-index-title {
  font-size: var(--text-xs);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-secondary);
}

.node-chip {
  padding: 4px 8px;
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-md);
  background: var(--color-bg-elevated);
  color: var(--color-text-primary);
  font-size: var(--text-xs);
  line-height: 1.2;
}

.runtime-summary {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}

.summary-card {
  padding: 12px 14px;
  border-radius: var(--radius-lg);
  background: var(--color-bg-elevated);
  border: 1px solid var(--color-border-base);
  display: flex;
  justify-content: space-between;
  align-items: baseline;
}

.summary-card.healthy {
  border-color: var(--color-up-border);
  background: var(--color-up-bg);
}

.summary-card.warning {
  border-color: color-mix(in srgb, var(--color-warning) 42%, var(--color-border-base));
  background: var(--color-warning-bg);
}

.summary-card.risk {
  border-color: var(--color-down-border);
  background: var(--color-down-bg);
}

.summary-label {
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
}

.risk-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 12px 0 16px;
  align-items: center;
}

.risk-strip-title {
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
  margin-right: 4px;
}

.risk-chip {
  font-size: var(--text-xs);
  border: 1px solid;
  border-radius: 999px;
  padding: 4px 10px;
  border-color: var(--status-color);
  background: var(--color-bg-elevated);
  color: var(--status-color);
}

.legend {
  display: flex;
  gap: 20px;
  justify-content: center;
  padding: 12px 0 4px;
  flex-wrap: wrap;
}

.legend-item {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--text-sm);
  color: var(--color-text-secondary);
}

.dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  display: inline-block;
}

.dot.source {
  background: var(--color-info);
}
.dot.ods {
  background: var(--color-brand-500);
}
.dot.dwd {
  background: var(--color-warning);
}
.dot.dws {
  background: var(--color-down);
}
.dot.ads {
  background: var(--color-cognition);
}
.dot.api {
  background: var(--color-up);
}

.status-dot {
  width: 18px;
  height: 4px;
  border-radius: 999px;
  display: inline-block;
}

.status-dot.running {
  background: var(--color-up);
}
.status-dot.degraded {
  background: var(--color-warning);
}
.status-dot.risk {
  background: var(--color-down);
}
.status-dot.idle {
  background: var(--color-text-tertiary);
}

.load-error {
  padding: 24px;
  text-align: center;
}
</style>
