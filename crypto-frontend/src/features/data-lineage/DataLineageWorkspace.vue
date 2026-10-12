<template>
  <PageShell :data-state="lineageDataState.state" :aria-busy="lineageDataState.state === 'loading'">
    <template #actions>
      <el-radio-group v-model="layoutMode" size="default" :disabled="permissionDenied">
        <el-radio-button value="graph">拓扑图</el-radio-button>
        <el-radio-button value="sankey">桑基图</el-radio-button>
      </el-radio-group>
      <el-button
        :disabled="permissionDenied"
        :aria-expanded="nodeListOpen"
        aria-controls="lineage-node-list"
        @click="nodeListOpen = !nodeListOpen"
      >
        {{ nodeListOpen ? '收起节点清单' : '展开节点清单' }}
      </el-button>
      <el-button :icon="Refresh" :loading="loading" @click="fetchLineage">
        {{ permissionDenied ? '重新检查权限' : '刷新' }}
      </el-button>
    </template>

    <LoadErrorPlaceholder v-if="permissionDenied" :data-state="lineageDataState" />
    <el-card v-else>
      <div v-if="lineageDataState.state === 'error'" class="load-error" role="alert">
        <el-alert :title="loadError" type="error" :closable="false" show-icon />
        <el-button class="retry-button" @click="fetchLineage"> 重试 </el-button>
      </div>
      <div
        v-else-if="lineageDataState.state === 'loading' && nodes.length === 0"
        class="loading-placeholder"
        v-loading="true"
        element-loading-text="加载血缘数据…"
      />

      <div v-if="loadWarning" class="load-warning" role="status">
        {{ loadWarning }}
        <el-button :disabled="loading" @click="fetchLineage">重试链路</el-button>
      </div>

      <div v-if="lineageDataState.state !== 'error' && nodes.length > 0" class="runtime-summary">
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

      <div
        v-if="!loadError && nodes.length > 0"
        class="lineage-workbench"
        :class="{ 'with-sidebar': nodeListOpen }"
      >
        <div class="chart-region">
          <div v-if="layoutMode === 'graph'" class="graph-controls" aria-label="血缘图缩放">
            <el-button
              size="small"
              aria-label="缩小血缘图"
              :disabled="chartScale <= 0.25"
              @click="chartScale = Math.max(0.25, chartScale - 0.25)"
              >−</el-button
            >
            <span>{{ Math.round(chartScale * 100) }}%</span>
            <el-button
              size="small"
              aria-label="放大血缘图"
              :disabled="chartScale >= 1.5"
              @click="chartScale = Math.min(1.5, chartScale + 0.25)"
              >+</el-button
            >
            <el-button size="small" @click="fitGraphWidth">适应宽度</el-button>
            <el-button size="small" @click="chartScale = 1">原始大小</el-button>
            <el-button size="small" :disabled="!selectedNode" @click="selectedNode = null">
              清除聚焦
            </el-button>
          </div>
          <p v-if="selectedNodeRecord" class="selection-summary" role="status">
            {{ nodeDescription(selectedNodeRecord) }}
          </p>
          <p class="chart-hint">
            {{
              layoutMode === 'graph'
                ? '箭头连接节点边界 · 点击节点聚焦上下游 · 横向滚动查看完整链路'
                : '结构桑基图 · 每条链路等权，不代表实测吞吐量；悬停节点查看全名，窄屏可横向滚动；孤立节点见节点清单'
            }}
          </p>
          <div
            ref="chartViewport"
            class="chart-scroll"
            tabindex="0"
            aria-label="可滚动的数据血缘图"
          >
            <div :style="{ zoom: layoutMode === 'graph' ? chartScale : 1 }">
              <svg
                v-if="layoutMode === 'graph'"
                class="lineage-topology"
                :width="topology.width"
                :height="topology.height"
                role="group"
                aria-label="数据流拓扑图"
              >
                <defs>
                  <marker
                    id="lineage-arrow"
                    markerWidth="8"
                    markerHeight="8"
                    refX="8"
                    refY="4"
                    orient="auto"
                    markerUnits="userSpaceOnUse"
                  >
                    <path d="M0,0 L8,4 L0,8 Z" fill="context-stroke" />
                  </marker>
                </defs>
                <g class="topology-columns" aria-hidden="true">
                  <g v-for="column in topology.columns" :key="column.layer">
                    <rect
                      :x="column.x"
                      :y="column.y"
                      :width="column.width"
                      :height="column.height"
                      rx="12"
                    />
                    <text :x="column.x + column.width / 2" :y="column.y + 24" text-anchor="middle">
                      {{ column.label }}
                    </text>
                  </g>
                </g>
                <g v-for="(edge, index) in topology.edges" :key="index">
                  <path
                    :d="edge.path"
                    fill="none"
                    :stroke="statusColor(edge.status)"
                    stroke-width="2"
                    stroke-linecap="round"
                    marker-end="url(#lineage-arrow)"
                    :opacity="
                      !selectedNode || edge.source === selectedNode || edge.target === selectedNode
                        ? 0.75
                        : 0.12
                    "
                  >
                    <title>
                      {{ edge.label }} · {{ formatStatus(edge.status) }} · {{ edge.description }}
                    </title>
                  </path>
                </g>
                <foreignObject
                  v-for="node in topology.nodes"
                  :key="node.id"
                  :x="node.x"
                  :y="node.y"
                  :width="node.width"
                  :height="node.height"
                >
                  <button
                    class="topology-node"
                    :class="{ selected: selectedNode === node.id }"
                    :style="{
                      '--node-color': layerColors[node.category] || chartColors['color-warning'],
                      '--status-color': statusColor(node.status)
                    }"
                    :aria-pressed="selectedNode === node.id"
                    :title="nodeDescription(node)"
                    @click="selectedNode = selectedNode === node.id ? null : node.id"
                  >
                    <span>{{ node.name }}</span
                    ><small>{{ formatStatus(node.status) }}</small>
                  </button>
                </foreignObject>
              </svg>
              <el-alert
                v-else-if="sankey.cyclic"
                title="链路包含循环依赖，桑基图无法准确表达，请使用拓扑图。"
                type="warning"
                :closable="false"
              />
              <el-empty v-else-if="!sankey.edges.length" description="暂无可展示的依赖链路" />
              <VChart
                v-else
                class="lineage-chart"
                :style="{ height: `${sankey.height}px`, width: '100%' }"
                :option="sankeyOption"
                :update-options="{ notMerge: true }"
                autoresize
                @click="selectSankeyNode"
              />
            </div>
          </div>
        </div>
        <aside
          v-if="nodeListOpen"
          id="lineage-node-list"
          class="node-index"
          aria-label="数据血缘节点清单"
        >
          <h3>节点清单 · {{ nodes.length }}</h3>
          <button
            v-for="node in nodes"
            :key="getLineageNodeId(node)"
            class="node-chip"
            :aria-pressed="selectedNode === getLineageNodeId(node)"
            :title="nodeDescription(node)"
            @click="
              selectedNode = selectedNode === getLineageNodeId(node) ? null : getLineageNodeId(node)
            "
          >
            <span>{{ node.name }}</span
            ><small>{{ formatStatus(node.status) }}</small>
          </button>
        </aside>
      </div>
      <el-empty
        v-if="!loadError && !loading && nodes.length === 0"
        description="当前没有可展示的数据血缘节点"
      />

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
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import VChart from 'vue-echarts'
import { Refresh } from '@element-plus/icons-vue'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { SankeyChart } from 'echarts/charts'
import { TooltipComponent, LegendComponent } from 'echarts/components'
import { PageShell } from '@/components/layout'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import { getLineageLinks, getLineageNodes } from '@/api/dataLineage'
import { getLineageNodeId } from '@/contracts/dataLineage'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import { formatDateTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'
import { createDataState, DATA_STATES, isPermissionError } from '@/utils/dataState'
import { layoutLineage, layoutSankey } from './lineageLayout'

use([CanvasRenderer, SankeyChart, TooltipComponent, LegendComponent])

const layoutMode = ref('graph')
const loading = ref(false)
const loadError = ref('')
const loadWarning = ref('')
const nodes = ref([])
const links = ref([])
const permissionDenied = ref(false)
const lineageDataState = computed(() =>
  createDataState({
    state: permissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : loading.value
        ? DATA_STATES.LOADING
        : loadError.value
          ? DATA_STATES.ERROR
          : loadWarning.value
            ? DATA_STATES.DEGRADED
            : nodes.value.length
              ? DATA_STATES.SUCCESS
              : DATA_STATES.EMPTY,
    data: permissionDenied.value ? null : { nodes: nodes.value, links: links.value },
    source: 'lineage-api',
    errorCode: permissionDenied.value
      ? 'forbidden'
      : loadError.value
        ? 'lineage_nodes_unavailable'
        : loadWarning.value
          ? 'lineage_links_unavailable'
          : null,
    retryable: !permissionDenied.value && Boolean(loadError.value || loadWarning.value)
  })
)
const nodeListOpen = ref(false)
const selectedNode = ref(null)
const selectedNodeRecord = computed(() =>
  nodes.value.find((node) => getLineageNodeId(node) === selectedNode.value)
)
const focusedNames = computed(() => {
  const name = selectedNodeRecord.value?.name
  if (!name) return null
  return new Set([
    name,
    ...sankey.value.edges
      .filter((edge) => edge.source === name || edge.target === name)
      .flatMap((edge) => [edge.source, edge.target])
  ])
})
function selectSankeyNode(event) {
  if (event.dataType !== 'node') return
  const node = nodes.value.find((item) => item.name === event.name)
  if (!node) return
  const id = getLineageNodeId(node)
  selectedNode.value = selectedNode.value === id ? null : id
}
const chartScale = ref(1)
const chartViewport = ref(null)
const chartWidth = ref(980)
let chartResizeObserver = null
watch(chartViewport, (element) => {
  chartResizeObserver?.disconnect()
  if (!element) return
  chartWidth.value = element.clientWidth
  if (typeof ResizeObserver === 'undefined') return
  chartResizeObserver = new ResizeObserver(([entry]) => {
    chartWidth.value = entry.contentRect.width
  })
  chartResizeObserver.observe(element)
})
const fitGraphWidth = () => {
  const width = topology.value.width
  chartScale.value = Math.max(
    0.25,
    Math.min(1, (chartViewport.value?.clientWidth || width) / width)
  )
}
const topology = computed(() => layoutLineage(nodes.value, links.value))
const sankey = computed(() => layoutSankey(nodes.value, links.value))
const sankeyDepth = computed(() => Math.max(1, ...sankey.value.nodes.map((node) => node.depth)))
// 给终点标签留出空间，其余标签不能跨过下一列；完整名称仍由 tooltip 和清单提供。
const sankeyLabelWidth = computed(() =>
  Math.max(16, Math.min(160, (Math.max(720, chartWidth.value) - 130) / sankeyDepth.value - 24))
)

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

async function fetchLineage() {
  if (disposed) return
  const sequence = ++fetchSequence
  loading.value = true
  loadError.value = ''
  loadWarning.value = ''
  const [nodesResult, linksResult] = await Promise.allSettled([
    getLineageNodes(),
    getLineageLinks()
  ])
  if (sequence !== fetchSequence) return

  const results = [nodesResult, linksResult]
  if (results.some((result) => result.status === 'rejected' && isPermissionError(result.reason))) {
    permissionDenied.value = true
  }
  // A partial retry cannot establish access to the whole graph after a denial.
  if (permissionDenied.value && results.some((result) => result.status === 'rejected')) {
    nodes.value = []
    links.value = []
    selectedNode.value = null
    nodeListOpen.value = false
    loading.value = false
    return
  }
  permissionDenied.value = false

  if (nodesResult.status === 'rejected') {
    nodes.value = []
    links.value = []
    loadError.value = nodesResult.reason?.message || '加载血缘节点失败'
    devError('加载数据血缘节点失败:', nodesResult.reason)
  } else {
    nodes.value = nodesResult.value
    if (linksResult.status === 'fulfilled') {
      links.value = linksResult.value
    } else {
      links.value = []
      loadWarning.value = '血缘链路暂不可用，当前仅展示节点运行状态。'
      devError('加载数据血缘链路失败:', linksResult.reason)
    }
  }
  if (linksResult.status === 'rejected' && nodesResult.status === 'rejected') {
    devError('加载数据血缘链路失败:', linksResult.reason)
  }
  if (!selectedNodeRecord.value) selectedNode.value = null
  if (sequence === fetchSequence) loading.value = false
}

onMounted(fetchLineage)
let fetchSequence = 0
let disposed = false
onUnmounted(() => {
  chartResizeObserver?.disconnect()
  disposed = true
  fetchSequence++
})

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
)

const formatNodeLabel = (value, maxLength = 28) => {
  const text = String(value || '')
  return text.length > maxLength ? `${text.slice(0, maxLength - 1)}…` : text
}

function nodeDescription(node) {
  return [
    node.name,
    formatStatus(node.status),
    node.reason,
    node.lastSeenTime ? `最近活动：${formatTime(node.lastSeenTime)}` : '最近活动未知'
  ]
    .filter(Boolean)
    .join(' · ')
}

// 桑基图只表示结构关系，链路没有实测流量权重。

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
      emphasis: { focus: 'adjacency' },
      nodeAlign: 'left',
      layoutIterations: 32,
      nodeWidth: 14,
      nodeGap: 28,
      left: 20,
      right: 96,
      top: 32,
      bottom: 32,
      data: sankey.value.nodes.map((n) => ({
        name: n.name,
        depth: n.depth,
        itemStyle: {
          color: layerColors.value[n.category] || chartColors.value['color-text-secondary'],
          borderColor: statusColor(n.status),
          borderWidth: selectedNodeRecord.value?.name === n.name ? 4 : 2,
          opacity: !focusedNames.value || focusedNames.value.has(n.name) ? 1 : 0.25
        },
        label: {
          width: n.depth === sankeyDepth.value ? 80 : sankeyLabelWidth.value,
          opacity: !focusedNames.value || focusedNames.value.has(n.name) ? 1 : 0.25
        }
      })),
      links: sankey.value.edges.map((l) => ({
        source: l.source,
        target: l.target,
        value: 1,
        lineStyle: {
          color: statusColor(l.status),
          opacity:
            selectedNodeRecord.value &&
            l.source !== selectedNodeRecord.value.name &&
            l.target !== selectedNodeRecord.value.name
              ? 0.08
              : String(l.status || '').toUpperCase() === 'IDLE'
                ? 0.25
                : 0.45
        }
      })),
      label: {
        position: 'right',
        width: sankeyLabelWidth.value,
        overflow: 'truncate',
        fontSize: 12,
        color: chartColors.value['color-text-primary'],
        formatter: (params) => formatNodeLabel(params.name)
      }
    }
  ]
}))
</script>

<style scoped>
/* 顶部由 PageShell + #actions 统一；标题图表/布局切换已移上去 */

.lineage-chart {
  width: 100%;
  /* 窄屏在图表内部滚动，避免十余层依赖被压成不可识别的色块。 */
  min-width: 720px;
  min-height: 480px;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-elevated);
}

.lineage-chart :deep(.vue-echarts-inner) {
  flex: 1 1 auto;
  min-height: 0;
}

.loading-placeholder {
  height: 560px;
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

.lineage-workbench {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
.lineage-workbench.with-sidebar {
  grid-template-columns: minmax(0, 1fr) 248px;
}
.chart-region {
  min-width: 0;
}
.graph-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
  font-size: var(--text-sm);
  color: var(--color-text-secondary);
}
.chart-hint {
  color: var(--color-text-secondary);
  font-size: var(--text-sm);
  margin: 0 0 12px;
}
.selection-summary {
  margin: 0 0 12px;
  padding: 8px 12px;
  overflow-wrap: anywhere;
  color: var(--color-text-primary);
  background: var(--color-bg-hover);
  border-radius: var(--radius-md);
  font-size: var(--text-sm);
}
.chart-scroll {
  overflow: auto;
  max-height: 78vh;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-page);
}
.lineage-topology {
  display: block;
  background: var(--color-bg-elevated);
}
.topology-columns rect {
  fill: var(--color-bg-page);
  stroke: var(--color-border-light);
  stroke-width: 1;
}
.topology-columns text {
  fill: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.04em;
}
.topology-node {
  box-sizing: border-box;
  width: 100%;
  height: 100%;
  border: 1px solid var(--status-color);
  border-left: 4px solid var(--node-color);
  background: var(--color-bg-card);
  border-radius: var(--radius-md);
  padding: 8px 12px;
  text-align: left;
  color: var(--color-text-primary);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 4px;
}
.topology-node span {
  font-size: 12px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  line-height: 1.35;
}
.topology-node small,
.node-chip small {
  color: var(--color-text-secondary);
  font-size: 11px;
}
.topology-node.selected,
.node-chip[aria-pressed='true'] {
  background: var(--color-bg-hover);
  outline: 2px solid var(--color-brand-500);
  outline-offset: -2px;
}
.node-index {
  max-height: 80vh;
  overflow-y: auto;
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
}
.node-index h3 {
  margin: 0 0 12px;
  font-size: var(--text-sm);
}
.node-chip {
  width: 100%;
  text-align: left;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px;
  margin-bottom: 8px;
  white-space: normal;
  overflow-wrap: anywhere;
  border: 1px solid var(--color-border-base);
  background: var(--color-bg-elevated);
  color: var(--color-text-primary);
  border-radius: var(--radius-md);
  cursor: pointer;
}
@media (max-width: 768px) {
  .lineage-workbench.with-sidebar {
    grid-template-columns: minmax(0, 1fr);
  }
  .node-index {
    max-height: 320px;
  }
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
