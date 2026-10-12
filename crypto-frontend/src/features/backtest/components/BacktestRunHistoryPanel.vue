<template>
  <el-card
    shadow="hover"
    class="run-history-card"
    :data-state="runsDataState.state"
    :aria-busy="loading"
  >
    <template #header>
      <div class="card-header">
        <span class="card-title">回测历史</span>
        <el-button type="primary" size="small" :loading="loading" @click="fetchRuns"
          >刷新</el-button
        >
      </div>
    </template>

    <LoadErrorPlaceholder v-if="permissionDenied" :data-state="runsDataState" />
    <el-table
      v-else
      :data="runs"
      :scrollbar-tabindex="0"
      v-loading="loading"
      height="320"
      @row-click="handleRowClick"
    >
      <el-table-column prop="strategyType" label="策略" width="100">
        <template #default="{ row }">
          <el-tag size="small">{{ row.strategyType || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="symbol" label="交易对" width="110" />
      <el-table-column prop="totalReturn" label="总收益" width="100" sortable>
        <template #default="{ row }">
          <span :class="returnClass(row.totalReturn)">
            {{ formatReturn(row.totalReturn) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column prop="maxDrawdown" label="最大回撤" width="100">
        <template #default="{ row }">
          <span class="drawdown">{{ formatPercent(row.maxDrawdown) }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="sharpeRatio" label="Sharpe" width="80">
        <template #default="{ row }">
          {{ formatNumber(row.sharpeRatio) }}
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="80">
        <template #default="{ row }">
          <el-tag :type="row.status === 'COMPLETED' ? 'success' : 'info'" size="small">
            {{ row.status || '-' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="createdAt" label="创建时间" min-width="150">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="对比" width="60" fixed="right">
        <template #default="{ row }">
          <el-checkbox
            :aria-label="`对比运行 ${row.runId}`"
            :model-value="isSelected(row.runId)"
            :disabled="!isSelected(row.runId) && selectedRuns.length >= 2"
            @click.stop
            @change="(v) => toggleSelect(row.runId, v)"
          />
        </template>
      </el-table-column>
    </el-table>

    <!-- 对比面板 -->
    <div v-if="selectedRuns.length === 2" class="compare-section">
      <div class="compare-title">运行对比：{{ selectedRuns[0] }} vs {{ selectedRuns[1] }}</div>
      <div class="compare-grid">
        <div class="compare-header" />
        <div class="compare-header">Run A</div>
        <div class="compare-header">Run B</div>
        <div class="compare-header">差异</div>

        <template v-for="metric in compareMetrics" :key="metric.key">
          <div class="compare-label">{{ metric.label }}</div>
          <div class="compare-value">{{ metric.formatFn(getRunData(0)?.[metric.key]) }}</div>
          <div class="compare-value">{{ metric.formatFn(getRunData(1)?.[metric.key]) }}</div>
          <div
            class="compare-diff"
            :class="diffClass(metric, getRunData(0)?.[metric.key], getRunData(1)?.[metric.key])"
          >
            {{ formatDiff(metric, getRunData(0)?.[metric.key], getRunData(1)?.[metric.key]) }}
          </div>
        </template>
      </div>
    </div>

    <el-alert
      v-if="runsDataState.state === 'error'"
      title="回测历史加载失败，请重试"
      type="error"
      :closable="false"
      show-icon
    />
    <el-empty
      v-else-if="runsDataState.state === 'empty'"
      description="尚无可对比运行；完成一次策略回测后将在此沉淀历史"
      :image-size="60"
    />
  </el-card>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { getRecentBacktestRuns } from '@/api/analysis'
import { formatDateTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'
import { createDataState, DATA_STATES, isPermissionError } from '@/utils/dataState'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'

const loading = ref(false)
/** @type {import('vue').Ref<import('@/contracts/backtest').BacktestRun[]>} */
const runs = ref([])
const loadError = ref(false)
const permissionDenied = ref(false)
const runsDataState = computed(() =>
  createDataState({
    state: permissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : loading.value
        ? DATA_STATES.LOADING
        : loadError.value
          ? DATA_STATES.ERROR
          : runs.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
    data: permissionDenied.value ? null : runs.value,
    errorCode: permissionDenied.value
      ? 'backtest_history_forbidden'
      : loadError.value
        ? 'backtest_history_unavailable'
        : null,
    retryable: !permissionDenied.value && loadError.value
  })
)
const selectedRuns = ref([])
let fetchSequence = 0
let disposed = false

const fetchRuns = async () => {
  if (disposed) return
  const sequence = ++fetchSequence
  loading.value = true
  loadError.value = false
  try {
    const res = await getRecentBacktestRuns(20)
    /** @type {import('@/contracts/backtest').RecentBacktestRunsResponse} */
    const payload = res
    if (!Array.isArray(payload)) throw new Error('回测历史响应格式无效')
    if (disposed || sequence !== fetchSequence) return
    runs.value = payload
    selectedRuns.value = selectedRuns.value.filter((id) => payload.some((run) => run.runId === id))
    permissionDenied.value = false
  } catch (err) {
    if (disposed || sequence !== fetchSequence) return
    devError('获取回测历史失败:', err)
    if (isPermissionError(err)) permissionDenied.value = true
    loadError.value = !permissionDenied.value
    runs.value = []
    selectedRuns.value = []
  } finally {
    if (!disposed && sequence === fetchSequence) loading.value = false
  }
}

onMounted(fetchRuns)
onUnmounted(() => {
  disposed = true
  fetchSequence++
})

const isSelected = (runId) => selectedRuns.value.includes(runId)

const toggleSelect = (runId, checked) => {
  if (disposed || permissionDenied.value || !runs.value.some((run) => run.runId === runId)) return
  if (checked) {
    if (!isSelected(runId) && selectedRuns.value.length < 2) selectedRuns.value.push(runId)
  } else {
    selectedRuns.value = selectedRuns.value.filter((id) => id !== runId)
  }
}

const getRunData = (index) => {
  const runId = selectedRuns.value[index]
  return runs.value.find((r) => r.runId === runId)
}

const handleRowClick = (row) => {
  if (!row?.runId) return
  toggleSelect(row.runId, !isSelected(row.runId))
}

// 对比指标定义
const compareMetrics = [
  { key: 'totalReturn', label: '总收益', formatFn: formatReturn, higherBetter: true },
  { key: 'maxDrawdown', label: '最大回撤', formatFn: formatPercent, higherBetter: false },
  { key: 'sharpeRatio', label: 'Sharpe', formatFn: formatNumber, higherBetter: true },
  { key: 'initialCash', label: '初始资金', formatFn: formatCash, higherBetter: null },
  { key: 'finalCash', label: '最终资金', formatFn: formatCash, higherBetter: true }
]

function formatReturn(val) {
  const v = metricNumber(val)
  if (v === null) return '--'
  return `${v >= 0 ? '+' : ''}${v.toFixed(2)}%`
}

function formatPercent(val) {
  const v = metricNumber(val)
  return v === null ? '--' : `${v.toFixed(2)}%`
}

function formatNumber(val) {
  const v = metricNumber(val)
  return v === null ? '--' : v.toFixed(2)
}

function formatCash(val) {
  const v = metricNumber(val)
  if (v === null) return '--'
  return v.toLocaleString('en-US', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
  })
}

function formatTime(date) {
  return formatDateTime(date, { showDate: true, showSeconds: false })
}

function returnClass(val) {
  const v = metricNumber(val)
  if (v === null) return ''
  if (v > 0) return 'positive'
  if (v < 0) return 'negative'
  return ''
}

function formatDiff(metric, a, b) {
  const left = metricNumber(a)
  const right = metricNumber(b)
  if (left === null || right === null) return '--'
  const diff = left - right
  const sign = diff >= 0 ? '+' : ''
  return `${sign}${diff.toFixed(2)}`
}

function diffClass(metric, a, b) {
  if (metric.higherBetter === null) return ''
  const left = metricNumber(a)
  const right = metricNumber(b)
  if (left === null || right === null) return ''
  const diff = left - right
  if (metric.higherBetter) {
    return diff > 0 ? 'diff-better' : diff < 0 ? 'diff-worse' : ''
  }
  return diff < 0 ? 'diff-better' : diff > 0 ? 'diff-worse' : ''
}

function metricNumber(value) {
  if (typeof value !== 'number' && typeof value !== 'string') return null
  if (typeof value === 'string' && !value.trim()) return null
  const number = Number(value)
  return Number.isFinite(number) ? number : null
}
</script>

<style scoped>
.run-history-card {
  height: 100%;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  font-size: var(--text-md);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-primary);
}

.positive {
  color: var(--color-up);
  font-weight: var(--font-weight-semibold);
}
.negative {
  color: var(--color-down);
  font-weight: var(--font-weight-semibold);
}
.drawdown {
  color: var(--color-warning-hover);
}

/* 对比面板 */
.compare-section {
  margin-top: 16px;
  padding: 14px;
  background: var(--color-bg-elevated);
  border-radius: var(--radius-lg);
  border: 1px solid var(--color-border-base);
}

.compare-title {
  font-size: var(--text-base);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-primary);
  margin-bottom: 12px;
}

.compare-grid {
  display: grid;
  grid-template-columns: 90px 1fr 1fr 80px;
  gap: 6px 12px;
  font-size: var(--text-sm);
}

.compare-header {
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-secondary);
  padding-bottom: 4px;
  border-bottom: 1px solid var(--color-border-base);
}

.compare-label {
  color: var(--color-text-secondary);
  font-weight: var(--font-weight-medium);
}

.compare-value {
  color: var(--color-text-primary);
  font-weight: var(--font-weight-semibold);
  font-family: var(--font-mono);
}

.compare-diff {
  font-family: var(--font-mono);
  font-weight: var(--font-weight-semibold);
}

.diff-better {
  color: var(--color-up);
}
.diff-worse {
  color: var(--color-down);
}
</style>
