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

      <v-chart
        v-else
        class="lineage-chart"
        :option="chartOption"
        autoresize
      />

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

async function fetchLineage() {
  loading.value = true
  loadError.value = ''
  try {
    const [nodesRes, linksRes] = await Promise.all([
      request.get('/v2/lineage/nodes'),
      request.get('/v2/lineage/links')
    ])
    nodes.value = Array.isArray(nodesRes) ? nodesRes : []
    links.value = Array.isArray(linksRes) ? linksRes : []
  } catch (err) {
    loadError.value = err?.message ?? '加载血缘数据失败'
  } finally {
    loading.value = false
  }
}

onMounted(fetchLineage)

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
      itemStyle: { color: LAYER_COLORS[node.category] || '#64748b' }
    }
  })
})

const graphOption = computed(() => ({
  tooltip: {
    trigger: 'item',
    formatter: (params) => {
      if (params.dataType === 'edge') {
        return `${params.data.source} → ${params.data.target}`
      }
      return `<b>${params.data.name}</b><br/>层级: ${params.data.category}`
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
    links: links.value.map(l => ({ ...l, lineStyle: { color: '#bbb' } }))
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
      itemStyle: { color: LAYER_COLORS[n.category] || '#64748b' }
    })),
    links: links.value.map(l => ({ source: l.source, target: l.target, value: 1 })),
    lineStyle: { color: 'gradient', opacity: 0.4 },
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

.load-error {
  padding: 24px;
  text-align: center;
}
</style>
