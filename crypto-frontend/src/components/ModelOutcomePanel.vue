<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">🎯 信号后验评估</span>
        <div class="header-tags">
          <el-tag size="small" :type="recommendationTagType">
            {{ recommendation.status || 'NO_DATA' }}
          </el-tag>
          <el-tag size="small" :type="gateTagType">
            {{ gate.gateStatus || 'NO_GATE' }}
          </el-tag>
          <el-tag size="small" :type="registryTagType"> Registry {{ registryStatusText }} </el-tag>
          <el-tag size="small" :type="summary.hitRate >= 55 ? 'success' : 'warning'">
            命中率 {{ formatPercent(summary.hitRate) }}
          </el-tag>
        </div>
      </div>
    </template>

    <div class="summary-grid">
      <div class="summary-item">
        <div class="summary-label">事实口径</div>
        <div class="summary-value">{{ pathTypeText }}</div>
      </div>
      <div class="summary-item">
        <div class="summary-label">评估窗口</div>
        <div class="summary-value">{{ summary.horizonMinutes || 0 }}m</div>
      </div>
      <div class="summary-item">
        <div class="summary-label">命中 / 失误 / 中性</div>
        <div class="summary-value">
          {{ summary.hitCount || 0 }} / {{ summary.missCount || 0 }} /
          {{ summary.neutralCount || 0 }}
        </div>
      </div>
      <div class="summary-item">
        <div class="summary-label">平均收益</div>
        <div class="summary-value" :class="getReturnClass(summary.avgReturnBps)">
          {{ formatBps(summary.avgReturnBps) }}
        </div>
      </div>
      <div class="summary-item">
        <div class="summary-label">方向对齐收益</div>
        <div class="summary-value" :class="getReturnClass(summary.avgAlignedReturnBps)">
          {{ formatBps(summary.avgAlignedReturnBps) }}
        </div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">当前推荐模型</div>
        <div class="summary-value">{{ recommendation.recommendedModel || '-' }}</div>
        <div class="summary-subtle">{{ recommendation.reason || 'no-scorecard-data' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">门控选中模型</div>
        <div class="summary-value">{{ gate.selectedModel || '-' }}</div>
        <div class="summary-subtle">{{ gate.gateAction || 'HOLD_BASELINE' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">治理决策</div>
        <div class="summary-value">{{ governanceDecision.status || 'NO_DECISION' }}</div>
        <div class="summary-subtle">{{ governanceDecision.action || 'WAIT_FOR_SCORECARD' }}</div>
      </div>
      <div class="summary-item recommendation">
        <div class="summary-label">模型 Registry</div>
        <div class="summary-value">{{ registryStatusText }}</div>
        <div class="summary-subtle">{{ registrySubtleText }}</div>
      </div>
    </div>

    <div v-if="registryReasonTags.length > 0" class="registry-reasons">
      <el-tag v-for="reason in registryReasonTags" :key="reason" size="small" type="warning">
        {{ reason }}
      </el-tag>
    </div>

    <div v-if="registryEntryRows.length > 0" class="scorecard-section">
      <div class="section-title">物理模型 Registry</div>
      <el-table :data="registryEntryRows" height="180" stripe>
        <el-table-column prop="role" label="角色" width="90" />
        <el-table-column prop="modelName" label="模型" min-width="120">
          <template #default="{ row }">{{ row.modelName || row.model_name || '-' }}</template>
        </el-table-column>
        <el-table-column prop="modelVersion" label="版本" min-width="150">
          <template #default="{ row }">{{ row.modelVersion || row.model_version || '-' }}</template>
        </el-table-column>
        <el-table-column prop="featureVersion" label="特征版本" min-width="130">
          <template #default="{ row }">{{
            row.featureVersion || row.feature_version || '-'
          }}</template>
        </el-table-column>
        <el-table-column prop="trainingWindow" label="训练窗口" min-width="160">
          <template #default="{ row }">{{
            row.trainingWindow || row.training_window || '-'
          }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column prop="artifactSha256" label="Artifact Hash" min-width="150">
          <template #default="{ row }">{{
            shortHash(row.artifactSha256 || row.artifact_sha256)
          }}</template>
        </el-table-column>
      </el-table>
    </div>

    <div v-if="registryAuditRows.length > 0" class="scorecard-section">
      <div class="section-title">Registry 审计记录</div>
      <el-table :data="registryAuditRows" height="170" stripe>
        <el-table-column prop="createdAt" label="时间" min-width="150">
          <template #default="{ row }">{{ formatTime(row.createdAt || row.created_at) }}</template>
        </el-table-column>
        <el-table-column prop="changeType" label="变更" width="140">
          <template #default="{ row }">{{ row.changeType || row.change_type || '-' }}</template>
        </el-table-column>
        <el-table-column prop="modelName" label="模型" min-width="120">
          <template #default="{ row }">{{ row.modelName || row.model_name || '-' }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column prop="operator" label="操作人" width="110" />
        <el-table-column prop="reason" label="原因" min-width="190" />
      </el-table>
    </div>

    <div v-if="gateHistoryRows.length > 0" class="scorecard-section">
      <div class="section-title">最近门控变更</div>
      <el-table :data="gateHistoryRows" height="180" stripe>
        <el-table-column prop="updatedAt" label="变更时间" min-width="150">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column prop="changeType" label="变更类型" width="130" />
        <el-table-column prop="gateStatus" label="门控状态" width="140" />
        <el-table-column prop="selectedModel" label="选中模型" width="120" />
        <el-table-column prop="recommendedModel" label="推荐模型" width="120" />
      </el-table>
    </div>

    <div v-if="activeScorecardRows.length > 0" class="scorecard-section">
      <div class="section-title">线上生效评分卡</div>
      <el-table :data="activeScorecardRows" height="220" stripe>
        <el-table-column prop="model_name" label="模型" min-width="120">
          <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
        </el-table-column>
        <el-table-column prop="horizon_minutes" label="窗口" width="90">
          <template #default="{ row }"
            >{{ row.horizon_minutes || row.horizonMinutes || 0 }}m</template
          >
        </el-table-column>
        <el-table-column prop="sample_count" label="样本数" width="90">
          <template #default="{ row }">{{ row.sample_count || row.sampleCount || 0 }}</template>
        </el-table-column>
        <el-table-column prop="hit_rate" label="命中率" width="110">
          <template #default="{ row }">{{ formatPercent(row.hit_rate ?? row.hitRate) }}</template>
        </el-table-column>
        <el-table-column prop="avg_aligned_return_bps" label="方向收益(bps)" width="140">
          <template #default="{ row }">
            <span :class="getReturnClass(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps)">
              {{ formatBps(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="gate_status" label="最近门控" min-width="140">
          <template #default="{ row }">{{ row.gate_status || row.gateStatus || '-' }}</template>
        </el-table-column>
      </el-table>
    </div>

    <div v-if="scorecardRows.length > 0" class="scorecard-section">
      <div class="section-title">模型对比评分卡</div>
      <el-table :data="scorecardRows" height="220" stripe>
        <el-table-column prop="model_name" label="模型" min-width="120">
          <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
        </el-table-column>
        <el-table-column prop="horizon_minutes" label="窗口" width="90">
          <template #default="{ row }"
            >{{ row.horizon_minutes || row.horizonMinutes || 0 }}m</template
          >
        </el-table-column>
        <el-table-column prop="sample_count" label="样本数" width="90">
          <template #default="{ row }">{{ row.sample_count || row.sampleCount || 0 }}</template>
        </el-table-column>
        <el-table-column prop="hit_rate" label="命中率" width="110">
          <template #default="{ row }">{{ formatPercent(row.hit_rate ?? row.hitRate) }}</template>
        </el-table-column>
        <el-table-column prop="avg_aligned_return_bps" label="方向收益(bps)" width="140">
          <template #default="{ row }">
            <span :class="getReturnClass(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps)">
              {{ formatBps(row.avg_aligned_return_bps ?? row.avgAlignedReturnBps) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="latest_signal_ts" label="最近信号" min-width="150">
          <template #default="{ row }">
            {{
              formatTime(
                row.latest_signal_ts ||
                  row.latestSignalTs ||
                  row.latest_evaluated_at ||
                  row.latestEvaluatedAt
              )
            }}
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div class="section-title">后验明细</div>
    <el-table :data="outcomeRows" height="260" stripe>
      <el-table-column prop="evaluated_at" label="评估时间" min-width="150">
        <template #default="{ row }">
          {{ formatTime(row.evaluated_at || row.evaluatedAt || row.signal_ts || row.signalTs) }}
        </template>
      </el-table-column>
      <el-table-column prop="model_name" label="模型" width="120">
        <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
      </el-table-column>
      <el-table-column prop="signal" label="信号" width="90">
        <template #default="{ row }">
          <el-tag :type="getSignalTagType(row.signal)">{{ row.signal || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="outcome" label="结果" width="90">
        <template #default="{ row }">
          <el-tag :type="getOutcomeTagType(row.outcome)">{{ row.outcome || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="aligned_return_bps" label="方向收益(bps)" width="140">
        <template #default="{ row }">
          <span :class="getReturnClass(row.aligned_return_bps ?? row.alignedReturnBps)">
            {{ formatBps(row.aligned_return_bps ?? row.alignedReturnBps) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column prop="horizon_minutes" label="窗口" width="90">
        <template #default="{ row }"
          >{{ row.horizon_minutes || row.horizonMinutes || 0 }}m</template
        >
      </el-table-column>
      <el-table-column prop="gate_status" label="门控" width="130">
        <template #default="{ row }">{{ row.gate_status || row.gateStatus || '-' }}</template>
      </el-table-column>
    </el-table>

    <el-empty v-if="!items || items.length === 0" description="暂无后验评估数据" />
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatDateTime } from '@/utils/datetime'

const props = defineProps({
  summary: {
    type: Object,
    default: () => ({})
  },
  items: {
    type: Array,
    default: () => []
  },
  scorecards: {
    type: Array,
    default: () => []
  },
  activeScorecards: {
    type: Array,
    default: () => []
  },
  recommendation: {
    type: Object,
    default: () => ({})
  },
  governance: {
    type: Object,
    default: () => ({})
  },
  physicalRegistry: {
    type: Object,
    default: () => ({})
  },
  gate: {
    type: Object,
    default: () => ({})
  },
  gateHistory: {
    type: Array,
    default: () => []
  }
})

const outcomeRows = computed(() => (props.items || []).slice(0, 12))
const scorecardRows = computed(() => (props.scorecards || []).slice(0, 8))
const activeScorecardRows = computed(() => (props.activeScorecards || []).slice(0, 8))
const gateHistoryRows = computed(() => (props.gateHistory || []).slice(0, 5))
const pathTypeText = computed(() =>
  props.summary?.pathType === 'COMPARE' ? '模型对比路径' : '线上生效路径'
)
const governanceDecision = computed(() => props.governance?.decision || {})
const registrySnapshot = computed(() => props.physicalRegistry || {})
const registryEntryRows = computed(() => (registrySnapshot.value.entries || []).slice(0, 6))
const registryAuditRows = computed(() => (registrySnapshot.value.audits || []).slice(0, 6))
const registryReasonTags = computed(() => (registrySnapshot.value.reasons || []).slice(0, 4))
const registryStatusText = computed(() => {
  if (!registrySnapshot.value.physicalRegistryEnabled) {
    return 'CONFIG_ONLY'
  }
  return registrySnapshot.value.status || (registrySnapshot.value.ready ? 'PASS' : 'FAIL')
})
const registrySubtleText = computed(() => {
  const entries = registryEntryRows.value.length
  const audits = registryAuditRows.value.length
  if (!registrySnapshot.value.physicalRegistryEnabled) {
    return '当前使用配置兜底'
  }
  return `${entries} 个模型条目 / ${audits} 条审计`
})
const recommendationTagType = computed(() => {
  switch (props.recommendation?.status) {
    case 'PROMOTE_CANARY':
      return 'success'
    case 'OBSERVE_CANARY':
    case 'OBSERVE_BEST':
      return 'warning'
    case 'KEEP_BASELINE':
    case 'KEEP_CURRENT':
      return 'info'
    default:
      return 'info'
  }
})
const gateTagType = computed(() => {
  switch (props.gate?.gateStatus) {
    case 'CANARY_PROMOTED':
      return 'success'
    case 'CANARY_OBSERVE':
    case 'MANUAL_REVIEW':
      return 'warning'
    case 'BASELINE_LOCKED':
    case 'FOLLOW_RECOMMENDATION':
      return 'info'
    default:
      return 'info'
  }
})
const registryTagType = computed(() => {
  if (!registrySnapshot.value.physicalRegistryEnabled) {
    return 'info'
  }
  if (registrySnapshot.value.ready || registrySnapshot.value.status === 'PASS') {
    return 'success'
  }
  if (registrySnapshot.value.status === 'CONFIG_FALLBACK') {
    return 'warning'
  }
  return 'danger'
})

const formatTime = (date) => formatDateTime(date, { showDate: true, showSeconds: true })

const formatPercent = (value) => {
  const safe = Number(value || 0)
  return `${safe.toFixed(2)}%`
}

const formatBps = (value) => {
  const safe = Number(value || 0)
  return `${safe >= 0 ? '+' : ''}${safe.toFixed(2)}`
}

const shortHash = (value) => {
  const text = String(value || '')
  if (!text) return '-'
  return text.length <= 14 ? text : `${text.slice(0, 10)}...${text.slice(-4)}`
}

const getSignalTagType = (signal) => {
  if (signal === 'BUY') return 'success'
  if (signal === 'SELL') return 'danger'
  return 'info'
}

const getOutcomeTagType = (outcome) => {
  if (outcome === 'HIT') return 'success'
  if (outcome === 'MISS') return 'danger'
  return 'info'
}

const getReturnClass = (value) => {
  const safe = Number(value || 0)
  if (safe > 0) return 'positive'
  if (safe < 0) return 'negative'
  return 'neutral'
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
  align-items: center;
  gap: 8px;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: #1e293b;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.scorecard-section {
  margin-bottom: 16px;
}

.registry-reasons {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0 0 16px;
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: #475569;
  margin: 0 0 10px;
}

.summary-item {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  padding: 12px 14px;
}

.summary-label {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 6px;
}

.summary-value {
  font-size: 18px;
  font-weight: 600;
  color: #0f172a;
}

.summary-subtle {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
}

.positive {
  color: #16a34a;
}

.negative {
  color: #dc2626;
}

.neutral {
  color: #475569;
}
</style>
