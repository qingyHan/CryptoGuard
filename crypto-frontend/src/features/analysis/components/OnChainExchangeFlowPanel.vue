<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">链上交易所流向</span>
        <div class="header-tags">
          <el-tag size="small" :type="statusTagType">{{ statusText }}</el-tag>
          <el-tag size="small" :type="gradeTagType">{{ evidenceGrade }}</el-tag>
          <el-tag size="small" type="info">{{ flow.recentHours || 72 }}h</el-tag>
        </div>
      </div>
    </template>

    <div class="flow-grid">
      <div class="flow-item">
        <div class="flow-label">净流向 USD</div>
        <div class="flow-value" :class="netflowClass">
          {{ formatUsd(summary.netflow_usd ?? summary.netflowUsd) }}
        </div>
      </div>
      <div class="flow-item">
        <div class="flow-label">流入 / 流出</div>
        <div class="flow-value compact">
          {{ formatUsd(summary.inflow_usd ?? summary.inflowUsd) }} /
          {{ formatUsd(summary.outflow_usd ?? summary.outflowUsd) }}
        </div>
      </div>
      <div class="flow-item">
        <div class="flow-label">巨鲸转账</div>
        <div class="flow-value">{{ formatNumber(summary.whale_count ?? summary.whaleCount) }}</div>
      </div>
      <div class="flow-item">
        <div class="flow-label">最新信号</div>
        <div class="flow-value compact">{{ signalText }}</div>
      </div>
      <div class="flow-item">
        <div class="flow-label">标签覆盖</div>
        <div class="flow-value">
          {{ formatPercent(labelCoverage.label_coverage ?? labelCoverage.labelCoverage) }}
        </div>
      </div>
      <div class="flow-item">
        <div class="flow-label">证据评分</div>
        <div class="flow-value compact">{{ formatScore(evidenceScore.score) }}</div>
      </div>
    </div>

    <el-table :scrollbar-tabindex="0" v-if="flowRows.length > 0" :data="flowRows" height="220">
      <el-table-column prop="window_start" label="窗口" min-width="150">
        <template #default="{ row }">{{
          formatTime(row.window_start || row.windowStart)
        }}</template>
      </el-table-column>
      <el-table-column prop="netflow_signal" label="信号" width="140">
        <template #default="{ row }">
          <el-tag size="small" :type="getSignalTagType(row.netflow_signal || row.netflowSignal)">
            {{ normalizeSignal(row.netflow_signal || row.netflowSignal) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="netflow_usd" label="净流向" min-width="130" align="right">
        <template #default="{ row }">
          <span :class="getNetflowClass(row.netflow_usd ?? row.netflowUsd)">
            {{ formatUsd(row.netflow_usd ?? row.netflowUsd) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column prop="top_chain" label="主链" width="110">
        <template #default="{ row }">{{ row.top_chain || row.topChain || '-' }}</template>
      </el-table-column>
      <el-table-column prop="confidence" label="置信度" width="110" align="right">
        <template #default="{ row }">{{ formatPercent(row.confidence) }}</template>
      </el-table-column>
    </el-table>

    <el-empty v-else description="当前观察窗口未形成链上流向证据，可扩大时间范围后刷新" />
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatDateTime } from '@/utils/datetime'

const props = defineProps({
  flow: {
    type: Object,
    default: () => ({})
  }
})

const summary = computed(() => props.flow?.summary || {})
const labelCoverage = computed(() => props.flow?.labelCoverage || {})
const evidenceScore = computed(() => props.flow?.evidenceScore || {})
const flowRows = computed(() =>
  (Array.isArray(props.flow?.items) ? props.flow.items : []).slice(0, 12)
)
const statusText = computed(() => summary.value.status || props.flow?.status || 'NO_DATA')
const signalText = computed(() =>
  normalizeSignal(summary.value.latest_signal || summary.value.latestSignal)
)
const evidenceGrade = computed(() => evidenceScore.value?.grade || 'NO_EVIDENCE')
const statusTagType = computed(() => {
  const status = String(statusText.value || '').toUpperCase()
  if (status === 'READY') return 'success'
  if (status === 'QUERY_FAILED') return 'danger'
  return 'info'
})
const gradeTagType = computed(() => {
  const grade = String(evidenceGrade.value || '').toUpperCase()
  if (grade === 'STRONG') return 'success'
  if (grade === 'MODERATE') return 'warning'
  if (grade === 'WEAK') return 'danger'
  return 'info'
})
const netflowClass = computed(() =>
  getNetflowClass(summary.value.netflow_usd ?? summary.value.netflowUsd)
)

const normalizeSignal = (signal) => signal || 'NO_DATA'
const formatTime = (value) => formatDateTime(value, { showDate: true, showSeconds: false })

const formatNumber = (value) => {
  const safe = Number(value || 0)
  return safe.toLocaleString('zh-CN')
}

const formatUsd = (value) => {
  const safe = Number(value || 0)
  const sign = safe > 0 ? '+' : safe < 0 ? '-' : ''
  const abs = Math.abs(safe)
  if (abs >= 1_000_000) return `${sign}$${(abs / 1_000_000).toFixed(2)}M`
  if (abs >= 1_000) return `${sign}$${(abs / 1_000).toFixed(2)}K`
  return `${sign}$${abs.toFixed(2)}`
}

const formatPercent = (value) => `${(Number(value || 0) * 100).toFixed(1)}%`

const formatScore = (value) => {
  const safe = Number(value || 0)
  if (!Number.isFinite(safe) || safe <= 0) return '-'
  return safe.toFixed(2)
}

const getNetflowClass = (value) => {
  const safe = Number(value || 0)
  if (safe > 0) return 'negative'
  if (safe < 0) return 'positive'
  return 'neutral'
}

const getSignalTagType = (signal) => {
  const normalized = String(signal || '').toUpperCase()
  if (normalized.includes('OUTFLOW')) return 'success'
  if (normalized.includes('INFLOW')) return 'warning'
  return 'info'
}
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.header-tags {
  display: flex;
  gap: 8px;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.flow-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.flow-item {
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  padding: 12px 14px;
}

.flow-label {
  font-size: 12px;
  color: var(--color-text-secondary);
  margin-bottom: 6px;
}

.flow-value {
  font-size: 18px;
  font-weight: 600;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

.flow-value.compact {
  font-size: 15px;
}

.positive {
  color: var(--color-up);
}

.negative {
  color: var(--color-down);
}

.neutral {
  color: var(--color-text-secondary);
}
</style>
