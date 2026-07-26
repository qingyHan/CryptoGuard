<template>
  <div class="dq-panel">
    <div class="dq-header">
      <span class="title">数据质量（DQ）</span>
      <div class="header-tags">
        <el-tag size="small" :type="incidentTagType">
          事件态 {{ incident.status || 'STARTING' }}
        </el-tag>
        <el-tag
          size="small"
          :type="
            remediation.active ? (remediation.forceLoadShedding ? 'danger' : 'warning') : 'info'
          "
        >
          处置态 {{ remediation.active ? remediation.action : 'NONE' }}
        </el-tag>
        <el-tag
          size="small"
          :type="stats.avgScore >= 0.9 ? 'success' : stats.avgScore >= 0.75 ? 'warning' : 'danger'"
        >
          评分 {{ formatPercent(stats.avgScore, 1) }}
        </el-tag>
      </div>
    </div>

    <div class="dq-grid">
      <div class="dq-item">
        <div class="label">覆盖率</div>
        <div class="value">{{ formatPercent(stats.coverage, 1) }}</div>
      </div>
      <div class="dq-item">
        <div class="label">源覆盖率</div>
        <div class="value" :class="sourceHealth.globalCoverage >= 0.67 ? '' : 'warning'">
          {{ formatPercent(sourceHealth.globalCoverage, 1) }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">缺失率</div>
        <div class="value warning">{{ formatPercent(stats.missingRate, 2) }}</div>
      </div>
      <div class="dq-item">
        <div class="label">异常率</div>
        <div class="value danger">{{ formatPercent(stats.outlierRate, 2) }}</div>
      </div>
      <div class="dq-item">
        <div class="label">采集质量</div>
        <div class="value">{{ formatDecimal(stats.avgScore, 3) }}</div>
      </div>
      <div class="dq-item">
        <div class="label">降级交易对</div>
        <div class="value" :class="sourceHealth.degradedSymbols > 0 ? 'danger' : ''">
          {{ sourceHealth.degradedSymbols }}/{{ sourceHealth.activeSymbols || 0 }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">隔离事件(24h)</div>
        <div class="value" :class="quarantine.totalLast24h > 0 ? 'danger' : ''">
          {{ quarantine.totalLast24h || 0 }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">主要原因</div>
        <div class="value small" :class="quarantine.topReason ? 'warning' : ''">
          {{ quarantine.topReason || '无' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">当前事件态</div>
        <div data-testid="dq-incident-status" class="value small" :class="incidentValueClass">
          {{ incident.status || 'STARTING' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">升级原因</div>
        <div data-testid="dq-incident-reason" class="value small" :class="incidentValueClass">
          {{ incidentReasonText }}
        </div>
      </div>
      <div v-if="incidentSourceText" class="dq-item">
        <div class="label">事件来源</div>
        <div class="value small">{{ incidentSourceText }}</div>
      </div>
      <div class="dq-item">
        <div class="label">自动处置</div>
        <div class="value small" :class="remediation.active ? 'warning' : ''">
          {{ remediation.active ? remediation.action : '未触发' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">处置来源</div>
        <div class="value small" :class="remediation.exchange ? 'danger' : ''">
          {{ remediation.exchange || '无' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">最近处置变更</div>
        <div class="value small" :class="latestRemediation.changeType ? 'warning' : ''">
          {{ latestRemediation.changeType || '无' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">最近处置动作</div>
        <div class="value small" :class="latestRemediation.action ? 'danger' : ''">
          {{ latestRemediation.action || '无' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">人工接管</div>
        <div class="value small" :class="manualOverride.active ? 'warning' : ''">
          {{ manualOverride.active ? manualOverride.action : 'AUTO' }}
        </div>
      </div>
      <div class="dq-item">
        <div class="label">人工确认</div>
        <div class="value small" :class="acknowledgement.active ? 'warning' : ''">
          {{ acknowledgement.active ? acknowledgement.operator || 'ACKED' : '待确认' }}
        </div>
      </div>
    </div>

    <div class="dq-chart">
      <v-chart :option="dqTrendOption" style="height: 160px" autoresize />
    </div>

    <div class="dq-chart source-trend">
      <div class="trend-title">源覆盖率趋势</div>
      <v-chart :option="sourceTrendOption" style="height: 140px" autoresize />
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import { TooltipComponent, GridComponent } from 'echarts/components'
import { formatTimeOnly } from '@/utils/datetime'

use([CanvasRenderer, LineChart, TooltipComponent, GridComponent])

const props = defineProps({
  stats: {
    type: Object,
    default: () => ({ avgScore: 0, missingRate: 0, outlierRate: 0, coverage: 0 })
  },
  sourceHealth: {
    type: Object,
    default: () => ({ globalCoverage: 0, degradedSymbols: 0, activeSymbols: 0 })
  },
  quarantine: {
    type: Object,
    default: () => ({ totalLast24h: 0, topReason: '' })
  },
  incident: {
    type: Object,
    default: () => ({ status: 'STARTING', statusReason: 'not-evaluated-yet' })
  },
  remediation: {
    type: Object,
    default: () => ({ active: false, action: 'NONE', exchange: '', forceLoadShedding: false })
  },
  remediationHistory: {
    type: Array,
    default: () => []
  },
  manualOverride: {
    type: Object,
    default: () => ({ active: false, action: 'AUTO' })
  },
  acknowledgement: {
    type: Object,
    default: () => ({ active: false, operator: '' })
  },
  dqTrend: { type: Array, default: () => [] },
  sourceTrend: { type: Array, default: () => [] }
})

const formatDqTime = (ts) => formatTimeOnly(ts, { showSeconds: false, fallback: '' })

const toFiniteNumber = (value, fallback = 0) => {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric : fallback
}

const formatPercent = (value, digits = 1) => `${(toFiniteNumber(value) * 100).toFixed(digits)}%`

const formatDecimal = (value, digits = 3) => toFiniteNumber(value).toFixed(digits)

const incidentStatus = computed(() => String(props.incident?.status || 'STARTING').toUpperCase())

const incidentTagType = computed(() => {
  if (incidentStatus.value === 'ALERT') return 'danger'
  if (incidentStatus.value === 'WATCH' || incidentStatus.value === 'UNKNOWN') return 'warning'
  if (incidentStatus.value === 'PASS') return 'success'
  return 'info'
})

const incidentValueClass = computed(() => {
  if (incidentStatus.value === 'ALERT') return 'danger'
  if (incidentStatus.value === 'WATCH' || incidentStatus.value === 'UNKNOWN') return 'warning'
  return ''
})

const incidentSourceText = computed(() => {
  const label = String(props.incident?.sourceLabel || '').trim()
  if (label) return label
  const source = String(props.incident?.source || '').trim()
  if (!source) return ''
  if (source === 'release-gate') return '发布门禁'
  if (source === 'dq-current-state') return 'DQ当前状态'
  return source
})

const formatReasonText = (value, { fallback = '稳定' } = {}) => {
  if (!value) return fallback
  const raw = String(value)
  if (raw === 'stable') return '稳定'
  if (raw === 'not-evaluated-yet') return '等待评估'
  if (raw === 'ack-pending') return '等待人工确认'
  if (raw.includes('sourceHealth=')) {
    const fields = Object.fromEntries(
      raw.split(',').flatMap((part) => {
        const [key, val] = part.split('=')
        return key && val !== undefined ? [[key.trim(), val.trim()]] : []
      })
    )
    const coverage = toFiniteNumber(fields.coverage ?? props.sourceHealth.globalCoverage, 0)
    const degraded = fields.degradedSymbols ?? props.sourceHealth.degradedSymbols ?? 0
    const active = fields.activeSymbols ?? props.sourceHealth.activeSymbols ?? 0
    return `源健康 ${fields.sourceHealth || props.sourceHealth.status || 'UNKNOWN'}，覆盖率 ${(coverage * 100).toFixed(1)}%，退化 ${degraded}/${active}`
  }
  return raw
}

const incidentReasonText = computed(() =>
  formatReasonText(props.incident?.statusReason, {
    fallback: props.incident?.status === 'PASS' ? '稳定' : '等待评估'
  })
)

const latestRemediation = computed(() => {
  const first = Array.isArray(props.remediationHistory) ? props.remediationHistory[0] : null
  return first && typeof first === 'object'
    ? {
        changeType: first.changeType || '',
        action: first.action || '',
        scope: first.scope || '',
        exchange: first.exchange || ''
      }
    : {
        changeType: '',
        action: '',
        scope: '',
        exchange: ''
      }
})

const dqTrendOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    formatter: (params) => {
      const point = params[0]
      return `${point.axisValue}<br/>DQ评分: ${formatPercent(point.value, 2)}`
    }
  },
  xAxis: {
    type: 'category',
    data: props.dqTrend.map((item) => formatDqTime(item.ts)),
    boundaryGap: false,
    axisLabel: { fontSize: 10 }
  },
  yAxis: {
    type: 'value',
    min: 0,
    max: 1,
    axisLabel: { formatter: (val) => `${Math.round(val * 100)}%` }
  },
  grid: { left: '4%', right: '4%', bottom: '6%', top: '10%', containLabel: true },
  series: [
    {
      name: 'DQ评分',
      type: 'line',
      data: props.dqTrend.map((item) => toFiniteNumber(item.avg_score ?? item.avgScore, 0)),
      smooth: true,
      symbol: 'none',
      lineStyle: { width: 2, color: '#10b981' },
      areaStyle: {
        color: {
          type: 'linear',
          x: 0,
          y: 0,
          x2: 0,
          y2: 1,
          colorStops: [
            { offset: 0, color: 'rgba(16, 185, 129, 0.35)' },
            { offset: 1, color: 'rgba(16, 185, 129, 0.05)' }
          ]
        }
      }
    }
  ]
}))

const sourceTrendOption = computed(() => ({
  tooltip: {
    trigger: 'axis',
    formatter: (params) => {
      const point = params[0]
      return `${point.axisValue}<br/>源覆盖率: ${formatPercent(point.value, 2)}`
    }
  },
  xAxis: {
    type: 'category',
    data: props.sourceTrend.map((item) => formatDqTime(item.ts)),
    boundaryGap: false,
    axisLabel: { fontSize: 10 }
  },
  yAxis: {
    type: 'value',
    min: 0,
    max: 1,
    axisLabel: { formatter: (val) => `${Math.round(val * 100)}%` }
  },
  grid: { left: '4%', right: '4%', bottom: '6%', top: '10%', containLabel: true },
  series: [
    {
      name: '源覆盖率',
      type: 'line',
      data: props.sourceTrend.map((item) =>
        toFiniteNumber(item.global_coverage ?? item.globalCoverage, 0)
      ),
      smooth: true,
      symbol: 'none',
      lineStyle: { width: 2, color: '#2563eb' },
      areaStyle: {
        color: {
          type: 'linear',
          x: 0,
          y: 0,
          x2: 0,
          y2: 1,
          colorStops: [
            { offset: 0, color: 'rgba(37, 99, 235, 0.35)' },
            { offset: 1, color: 'rgba(37, 99, 235, 0.05)' }
          ]
        }
      }
    }
  ]
}))
</script>

<style scoped>
.dq-panel {
  background: #fff;
  border-radius: 8px;
  padding: 16px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.05);
  margin-bottom: 16px;
}

.dq-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.header-tags {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dq-header .title {
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
}

.dq-grid {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 12px;
  margin-bottom: 12px;
}

@media (max-width: 1200px) {
  .dq-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@media (max-width: 768px) {
  .dq-grid {
    grid-template-columns: repeat(2, 1fr);
  }
}

.dq-item {
  text-align: center;
  background: #f8fafc;
  padding: 10px;
  border-radius: 6px;
}

.dq-item .label {
  font-size: 11px;
  color: #64748b;
  margin-bottom: 4px;
}

.dq-item .value {
  font-size: 18px;
  font-weight: 700;
  color: #1e293b;
}

.dq-item .value.small {
  font-size: 14px;
  line-height: 1.3;
}

.dq-item .value.warning {
  color: #f59e0b;
}
.dq-item .value.danger {
  color: #ef4444;
}

.dq-chart {
  margin-top: 8px;
}

.trend-title {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 4px;
  padding-left: 4px;
}

.source-trend {
  margin-top: 4px;
}
</style>
