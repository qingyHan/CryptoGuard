<template>
  <div class="data-lineage-view">
    <el-card>
      <template #header>
        <div class="card-header">
          <span class="title">🔗 数据血缘图 (Data Lineage)</span>
          <div class="header-actions">
            <el-button-group size="small">
              <el-button
                :type="layoutMode === 'graph' ? 'primary' : 'default'"
                @click="layoutMode = 'graph'"
              >
                拓扑图
              </el-button>
              <el-button
                :type="layoutMode === 'sankey' ? 'primary' : 'default'"
                @click="layoutMode = 'sankey'"
              >
                桑基图
              </el-button>
            </el-button-group>
            <el-button
              size="small"
              :loading="loading"
              @click="fetchLineage"
            >
              刷新
            </el-button>
          </div>
        </div>
      </template>

      <div
        v-if="loadError"
        class="load-error"
      >
        <el-alert
          :title="loadError"
          type="error"
          :closable="false"
          show-icon
        />
        <el-button
          style="margin-top:10px"
          @click="fetchLineage"
        >
          重试
        </el-button>
      </div>
      <div
        v-else-if="loading && nodes.length === 0"
        class="loading-placeholder"
        v-loading="true"
        element-loading-text="加载血缘数据…"
        style="height:500px"
      />

      <div
        v-if="!loadError && nodes.length > 0"
        class="runtime-summary"
      >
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

      <v-chart
        v-if="!loadError && !(loading && nodes.length === 0)"
        class="lineage-chart"
        :option="chartOption"
        autoresize
      />

      <div
        v-if="!loadError && nodes.length > 0"
        class="node-index"
        aria-label="数据血缘节点清单"
      >
        <span class="node-index-title">节点清单</span>
        <span
          v-for="node in nodes"
          :key="node.id || node.name"
          class="node-chip"
        >
          {{ node.name }}
        </span>
      </div>

      <div
        v-if="!loadError && riskyNodes.length > 0"
        class="risk-strip"
      >
        <span class="risk-strip-title">运行态风险节点</span>
        <span
          v-for="node in riskyNodes"
          :key="node.name"
          class="risk-chip"
          :style="{ borderColor: statusColor(node.status), color: statusColor(node.status) }"
        >
          {{ node.name }} · {{ formatStatus(node.status) }}
        </span>
      </div>

      <div class="legend">
        <span class="legend-item">
          <span class="dot source" /> 数据源
        </span>
        <span class="legend-item">
          <span class="dot ods" /> ODS 层
        </span>
        <span class="legend-item">
          <span class="dot dwd" /> DWD 层
        </span>
        <span class="legend-item">
          <span class="dot dws" /> DWS 层
        </span>
        <span class="legend-item">
          <span class="dot ads" /> ADS 层
        </span>
        <span class="legend-item">
          <span class="dot api" /> API 服务
        </span>
        <span class="legend-item">
          <span class="status-dot running" /> 运行 / 推断正常
        </span>
        <span class="legend-item">
          <span class="status-dot degraded" /> 退化 / 检查点或 freshness 异常
        </span>
        <span class="legend-item">
          <span class="status-dot risk" /> 缺失 / stale / 失败
        </span>
        <span class="legend-item">
          <span class="status-dot idle" /> 低频或空闲支路
        </span>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { GraphChart, SankeyChart } from 'echarts/charts'
import { TooltipComponent, LegendComponent } from 'echarts/components'
import request from '@/utils/request'

use([CanvasRenderer, GraphChart, SankeyChart, TooltipComponent, LegendComponent])

const layoutMode = ref('graph')
const loading = ref(false)
const loadError = ref('')
const nodes = ref([])
const links = ref([])

// ── Layer colors ──
const LAYER_COLORS = {
  source: '#67C23A',
  ods:    '#409EFF',
  dwd:    '#E6A23C',
  dws:    '#F56C6C',
  ads:    '#9B59B6',
  api:    '#1ABC9C'
}

const STATUS_COLORS = {
  RUNNING: '#16A34A',
  INFERRED: '#16A34A',
  IDLE: '#94A3B8',
  UNOBSERVED: '#94A3B8',
  DEGRADED: '#F59E0B',
  STARTING: '#38BDF8',
  STALE: '#EF4444',
  FAILED: '#DC2626',
  MISSING: '#DC2626',
  STOPPED: '#64748B',
  ERROR: '#B91C1C',
  DISCONNECTED: '#B91C1C',
  UNKNOWN: '#64748B'
}

const RISK_STATUSES = new Set(['DEGRADED', 'STALE', 'FAILED', 'MISSING', 'STOPPED', 'ERROR', 'DISCONNECTED'])

function unwrapList(response) {
  if (Array.isArray(response)) {
    return response
  }
  return Array.isArray(response?.data) ? response.data : []
}

async function fetchLineage() {
  loading.value = true
  loadError.value = ''
  try {
    const [nodesRes, linksRes] = await Promise.all([
      request.get('/v2/lineage/nodes'),
      request.get('/v2/lineage/links')
    ])
    nodes.value = unwrapList(nodesRes)
    links.value = unwrapList(linksRes)
  } catch (err) {
    loadError.value = err?.message ?? '加载血缘数据失败'
  } finally {
    loading.value = false
  }
}

onMounted(fetchLineage)

function statusColor(status) {
  return STATUS_COLORS[String(status || 'UNKNOWN').toUpperCase()] || STATUS_COLORS.UNKNOWN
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
  return new Date(Number(timestamp)).toLocaleString()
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
  const counts = nodes.value.reduce((acc, node) => {
    const status = String(node.status || 'UNKNOWN').toUpperCase()
    acc.total += 1
    if (status === 'RUNNING' || status === 'INFERRED' || status === 'IDLE') {
      acc.healthy += 1
    }
    if (status === 'DEGRADED') {
      acc.degraded += 1
    }
    if (RISK_STATUSES.has(status)) {
      acc.risky += 1
    }
    return acc
  }, { total: 0, healthy: 0, degraded: 0, risky: 0 })
  return counts
})

const riskyNodes = computed(() =>
  nodes.value
    .filter(node => RISK_STATUSES.has(String(node.status || 'UNKNOWN').toUpperCase()))
    .sort((left, right) => riskRank(right.status) - riskRank(left.status))
    .slice(0, 8)
)

// ── Graph layout ──
const graphData = computed(() => {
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
      x: 80 + layer * 160,
      y: 60 + indexInLayer * 80,
      symbolSize: 35,
      itemStyle: {
        color: LAYER_COLORS[node.category] || '#64748b',
        borderColor: statusColor(node.status),
        borderWidth: 3,
        shadowBlur: RISK_STATUSES.has(String(node.status || '').toUpperCase()) ? 10 : 4,
        shadowColor: statusColor(node.status),
        opacity: String(node.status || '').toUpperCase() === 'IDLE' ? 0.65 : 1
      }
    }
  })
})

const graphOption = computed(() => ({
  tooltip: {
    trigger: 'item',
    formatter: (params) => {
      if (params.dataType === 'edge') {
        return [
          `<b>${params.data.source} → ${params.data.target}</b>`,
          `状态: ${formatStatus(params.data.status)}`,
          params.data.protocol ? `链路: ${params.data.protocol}` : '',
          params.data.description ? `说明: ${params.data.description}` : ''
        ].filter(Boolean).join('<br/>')
      }
      return [
        `<b>${params.data.name}</b>`,
        `层级: ${params.data.category}`,
        `状态: ${formatStatus(params.data.status)}`,
        params.data.required ? '必需节点: 是' : '必需节点: 否',
        params.data.lastSeenTime ? `最近活动: ${formatTime(params.data.lastSeenTime)}` : '',
        typeof params.data.lagSeconds === 'number' ? `滞后: ${params.data.lagSeconds}s` : '',
        params.data.throughputPerSecond ? `吞吐: ${Number(params.data.throughputPerSecond).toFixed(2)}/s` : '',
        params.data.reason ? `说明: ${params.data.reason}` : ''
      ].filter(Boolean).join('<br/>')
    }
  },
  series: [{
    type: 'graph',
    layout: 'none',
    roam: true,
    label: { show: true, fontSize: 11, formatter: '{b}' },
    edgeSymbol: ['none', 'arrow'],
    edgeSymbolSize: [0, 8],
    lineStyle: { color: '#aaa', width: 1.5, curveness: 0.2, opacity: 0.7 },
    emphasis: {
      focus: 'adjacency',
      lineStyle: { width: 3, opacity: 1 }
    },
    categories: Object.entries(LAYER_COLORS).map(([name, color]) => ({
      name,
      itemStyle: { color }
    })),
    data: graphData.value,
    links: links.value.map(l => ({
      ...l,
      lineStyle: {
        color: statusColor(l.status),
        width: String(l.status || '').toUpperCase() === 'RUNNING' ? 2.5 : 1.8,
        opacity: String(l.status || '').toUpperCase() === 'IDLE' ? 0.35 : 0.75
      }
    }))
  }]
}))

// ── Sankey layout ──
const sankeyOption = computed(() => ({
  tooltip: {
    trigger: 'item',
    formatter: (params) => {
      if (params.dataType === 'edge') {
        return `${params.data.source} → ${params.data.target}<br/>数据流`
      }
      return `<b>${params.name}</b>`
    }
  },
  series: [{
    type: 'sankey',
    layout: 'none',
    emphasis: { focus: 'adjacency' },
    nodeAlign: 'left',
    layoutIterations: 0,
    data: nodes.value.map(n => ({
      name: n.name,
      depth: Number(n.layer ?? 0),
      itemStyle: {
        color: LAYER_COLORS[n.category] || '#64748b',
        borderColor: statusColor(n.status),
        borderWidth: 2
      }
    })),
    links: links.value.map(l => ({
      source: l.source,
      target: l.target,
      value: 1,
      lineStyle: {
        color: statusColor(l.status),
        opacity: String(l.status || '').toUpperCase() === 'IDLE' ? 0.25 : 0.45
      }
    })),
    label: { fontSize: 10, color: '#333' }
  }]
}))

const chartOption = computed(() =>
  layoutMode.value === 'graph' ? graphOption.value : sankeyOption.value
)
</script>

<style scoped>
.data-lineage-view {
  padding: 20px;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.header-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.title {
  font-size: 16px;
  font-weight: 600;
}

.lineage-chart {
  width: 100%;
  height: 500px;
}

.node-index {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin: 10px 0 14px;
}

.node-index-title {
  font-size: 12px;
  font-weight: 600;
  color: #475569;
}

.node-chip {
  padding: 4px 8px;
  border: 1px solid #dbeafe;
  border-radius: 6px;
  background: #f8fafc;
  color: #334155;
  font-size: 12px;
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
  border-radius: 12px;
  background: linear-gradient(135deg, #f8fafc, #eef2ff);
  border: 1px solid #dbeafe;
  display: flex;
  justify-content: space-between;
  align-items: baseline;
}

.summary-card.healthy {
  border-color: #bbf7d0;
  background: linear-gradient(135deg, #f0fdf4, #dcfce7);
}

.summary-card.warning {
  border-color: #fde68a;
  background: linear-gradient(135deg, #fff7ed, #fef3c7);
}

.summary-card.risk {
  border-color: #fecaca;
  background: linear-gradient(135deg, #fff1f2, #fee2e2);
}

.summary-label {
  font-size: 12px;
  color: #64748b;
}

.risk-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 12px 0 16px;
  align-items: center;
}

.risk-strip-title {
  font-size: 12px;
  color: #64748b;
  margin-right: 4px;
}

.risk-chip {
  font-size: 12px;
  border: 1px solid;
  border-radius: 999px;
  padding: 4px 10px;
  background: rgba(255, 255, 255, 0.9);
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
  font-size: 13px;
  color: #666;
}

.dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  display: inline-block;
}

.dot.source { background: #67C23A; }
.dot.ods { background: #409EFF; }
.dot.dwd { background: #E6A23C; }
.dot.dws { background: #F56C6C; }
.dot.ads { background: #9B59B6; }
.dot.api { background: #1ABC9C; }

.status-dot {
  width: 18px;
  height: 4px;
  border-radius: 999px;
  display: inline-block;
}

.status-dot.running { background: #16A34A; }
.status-dot.degraded { background: #F59E0B; }
.status-dot.risk { background: #DC2626; }
.status-dot.idle { background: #94A3B8; }

.load-error {
  padding: 24px;
  text-align: center;
}
</style>
