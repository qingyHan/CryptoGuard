<template>
  <el-dialog v-model="visible" title="预警详情" width="600px">
    <el-descriptions :column="2" border v-if="alert">
      <el-descriptions-item label="交易对">{{ alert.symbol }}</el-descriptions-item>
      <el-descriptions-item label="预警类型">
        <el-tag :type="getAlertTypeTag(alert.alertType)">
          {{ getAlertTypeName(alert.alertType) }}
        </el-tag>
      </el-descriptions-item>
      <el-descriptions-item label="严重程度">
        <el-tag :type="getSeverityType(alert.severity)" effect="dark">
          {{ getSeverityName(alert.severity) }}
        </el-tag>
      </el-descriptions-item>
      <el-descriptions-item label="当前价格">
        {{ alert.currentPrice == null ? '未提供' : '$' + formatPrice(alert.currentPrice) }}
      </el-descriptions-item>
      <el-descriptions-item label="数据来源">{{
        getSourceName(alert.sourceExchange)
      }}</el-descriptions-item>
      <el-descriptions-item label="数据质量分">{{
        alert.dqScore ?? '未提供'
      }}</el-descriptions-item>
      <el-descriptions-item v-if="alert.sourceExchange === 'composite'" label="来源口径" :span="2">
        跨交易所市场分析，不代表单一交易所可执行报价；套利各腿来源见明细。
      </el-descriptions-item>
      <el-descriptions-item label="涨跌幅">
        <span
          v-if="alert.changePercent != null"
          :class="alert.changePercent >= 0 ? 'price-up' : 'price-down'"
        >
          {{ alert.changePercent >= 0 ? '+' : '' }}{{ alert.changePercent }}%
        </span>
        <span v-else class="no-data">-</span>
      </el-descriptions-item>
      <el-descriptions-item label="触发时间">{{
        formatTime(alert.triggerTime)
      }}</el-descriptions-item>
      <el-descriptions-item label="生命周期">
        <el-tag :type="getLifecycleTag(alert.lifecycleStatus)">
          {{ getLifecycleName(alert.lifecycleStatus || 'OPEN') }}
        </el-tag>
      </el-descriptions-item>
      <el-descriptions-item label="聚合次数">{{ alert.dedupCount || 1 }}</el-descriptions-item>
      <el-descriptions-item label="首次出现">{{
        formatTime(alert.firstSeenAt)
      }}</el-descriptions-item>
      <el-descriptions-item label="最近出现">{{
        formatTime(alert.lastSeenAt)
      }}</el-descriptions-item>
      <el-descriptions-item label="降噪截止">{{
        formatTime(alert.suppressedUntil)
      }}</el-descriptions-item>
      <el-descriptions-item label="路由通道">{{
        alert.routingChannel || 'realtime'
      }}</el-descriptions-item>
      <el-descriptions-item label="预警信息" :span="2">{{ alert.message }}</el-descriptions-item>
      <el-descriptions-item label="元数据" :span="2" v-if="alert.metadata">
        <div
          v-if="alert.alertType === 'PRICE_SPIKE' || alert.alertType === 'PRICE_DROP'"
          class="meta-card"
        >
          <div class="meta-row">
            <span class="meta-label">变动幅度</span>
            <span
              class="meta-value"
              :class="alert.alertType === 'PRICE_SPIKE' ? 'price-up' : 'price-down'"
            >
              {{ alert.alertType === 'PRICE_SPIKE' ? '+' : ''
              }}{{ alert.changePercent ?? alert.metadata?.changePercent ?? '-' }}%
            </span>
          </div>
          <div class="meta-row" v-if="alert.metadata?.threshold">
            <span class="meta-label">触发阈值</span>
            <span class="meta-value">{{ alert.metadata.threshold }}%</span>
          </div>
          <div class="meta-row" v-if="alert.metadata?.windowMinutes">
            <span class="meta-label">检测窗口</span>
            <span class="meta-value">{{ alert.metadata.windowMinutes }} 分钟</span>
          </div>
          <div class="meta-row" v-if="alert.metadata?.previousPrice">
            <span class="meta-label">变动前价格</span>
            <span class="meta-value">${{ formatPrice(alert.metadata.previousPrice) }}</span>
          </div>
        </div>

        <div
          v-else-if="alert.alertType === 'ARBITRAGE_OPPORTUNITY'"
          class="meta-card arbitrage-card"
        >
          <div class="arb-route">
            <div class="arb-exchange">
              <span class="arb-label">低价所</span>
              <span class="arb-name">{{ alert.metadata?.minExchange || '-' }}</span>
              <span class="arb-price">${{ formatPrice(alert.metadata?.minPrice) }}</span>
            </div>
            <div class="arb-arrow">
              <span
                class="arb-spread"
                :class="(alert.metadata?.spreadPct || 0) >= 0.5 ? 'high-spread' : ''"
              >
                {{ alert.metadata?.spreadPct || alert.changePercent || '-' }}%
              </span>
              →
            </div>
            <div class="arb-exchange">
              <span class="arb-label">高价所</span>
              <span class="arb-name">{{ alert.metadata?.maxExchange || '-' }}</span>
              <span class="arb-price">${{ formatPrice(alert.metadata?.maxPrice) }}</span>
            </div>
          </div>
          <div class="meta-row" v-if="alert.metadata?.durationMs">
            <span class="meta-label">持续时间</span>
            <span class="meta-value">{{ (alert.metadata.durationMs / 1000).toFixed(1) }}s</span>
          </div>
        </div>

        <div v-else-if="alert.alertType === 'VOLUME_ANOMALY'" class="meta-card">
          <div class="meta-row" v-if="alert.metadata?.currentVolume">
            <span class="meta-label">当前成交量</span>
            <span class="meta-value highlight">{{
              formatLargeNumber(alert.metadata.currentVolume)
            }}</span>
          </div>
          <div class="meta-row" v-if="alert.metadata?.avgVolume">
            <span class="meta-label">均值成交量</span>
            <span class="meta-value">{{ formatLargeNumber(alert.metadata.avgVolume) }}</span>
          </div>
          <div class="meta-row" v-if="alert.metadata?.volumeMultiplier">
            <span class="meta-label">放大倍数</span>
            <span class="meta-value highlight"
              >{{ Number(alert.metadata.volumeMultiplier).toFixed(1) }}x</span
            >
          </div>
          <div class="meta-row" v-if="alert.metadata?.statisticsWindowMinutes">
            <span class="meta-label">统计窗口</span>
            <span class="meta-value">{{ alert.metadata.statisticsWindowMinutes }} 分钟</span>
          </div>
        </div>

        <div v-else-if="alert.alertType === 'WHALE_TRADE'" class="meta-card">
          <div class="meta-row" v-if="alert.metadata?.tradeAmount">
            <span class="meta-label">交易金额</span>
            <span class="meta-value highlight"
              >${{ formatLargeNumber(alert.metadata.tradeAmount) }}</span
            >
          </div>
          <div class="meta-row" v-if="alert.metadata?.tradeDirection">
            <span class="meta-label">交易方向</span>
            <el-tag
              :type="alert.metadata.tradeDirection === 'BUY' ? 'success' : 'danger'"
              size="small"
            >
              {{ alert.metadata.tradeDirection === 'BUY' ? '买入' : '卖出' }}
            </el-tag>
          </div>
          <div class="meta-row" v-if="alert.metadata?.tradeCount">
            <span class="meta-label">交易笔数</span>
            <span class="meta-value">{{ alert.metadata.tradeCount }}</span>
          </div>
        </div>

        <div v-else class="meta-card">
          <pre class="meta-json">{{ JSON.stringify(alert.metadata, null, 2) }}</pre>
        </div>
      </el-descriptions-item>

      <el-descriptions-item label="自动简报" :span="2" v-if="alertBrief">
        <div class="brief-card">
          <div class="brief-header">
            <span class="brief-title">自动简报</span>
            <el-tag v-if="alertBrief.isAdvisoryOnly !== false" type="info" size="small"
              >只读建议</el-tag
            >
          </div>
          <div class="brief-summary">{{ alertBrief.summary }}</div>
          <div class="brief-grounding-warning" v-if="briefGroundingUnavailable">
            <span>项目证据不可用</span>
            <span>· {{ briefMissingReasonLabel }}</span>
          </div>
          <div class="brief-metrics" v-if="briefHitRate">
            <div class="brief-metric">
              <span class="brief-label">历史命中率</span>
              <span class="brief-value">{{ formatRatioPercent(briefHitRate.winRate) }}</span>
            </div>
            <div class="brief-metric">
              <span class="brief-label">样本数</span>
              <span class="brief-value">{{ briefHitRate.sampleCount || 0 }}</span>
            </div>
            <div class="brief-metric">
              <span class="brief-label">30m平均收益</span>
              <span class="brief-value">{{ formatReturnPercent(briefHitRate.avgReturn30m) }}</span>
            </div>
          </div>
          <div class="brief-recommendation">{{ alertBrief.recommendation }}</div>
          <div class="brief-evidence" v-if="briefEvidenceRefs.length">
            <div class="brief-evidence-title">{{ briefEvidenceTitle }}</div>
            <div
              v-for="ref in briefEvidenceRefs"
              :key="ref.nodeId"
              class="brief-evidence-row"
              :class="{ synthetic: ref.provenance === 'SYNTHETIC' }"
            >
              <div class="brief-evidence-main">
                <span class="brief-evidence-node">{{ ref.nodeId }}</span>
                <ProvenanceBadge :value="ref.provenance" />
              </div>
              <div class="brief-evidence-meta">{{ ref.toolName }} · {{ ref.source }}</div>
              <div class="brief-evidence-time" v-if="ref.observedAt">
                观测时间 {{ formatTime(ref.observedAt) }}
              </div>
              <div class="brief-evidence-warning" v-if="ref.provenance === 'SYNTHETIC'">
                合成证据，仅作降级参考
              </div>
              <div class="brief-evidence-warning normalized" v-if="ref.provenanceWarning">
                来源标记已规范化
                <span v-if="ref.originalProvenance"
                  >：{{ ref.originalProvenance }} → {{ ref.provenance }}</span
                >
              </div>
            </div>
          </div>
        </div>
      </el-descriptions-item>

      <el-descriptions-item label="智能归因" :span="2" v-if="alert.metadata?.explanation">
        <div class="explanation-card">
          <div class="explanation-badge">
            <span class="badge-icon">AI</span>
            <span class="badge-text">AI 归因分析</span>
          </div>
          <div class="explanation-content" v-html="formatExplanation(alert.metadata.explanation)" />
        </div>
      </el-descriptions-item>
    </el-descriptions>
  </el-dialog>
</template>

<script setup>
import { computed } from 'vue'
import { useAlertPresentation } from '@/composables/useAlertPresentation'
import ProvenanceBadge from '@/components/ProvenanceBadge.vue'

const props = defineProps({
  modelValue: {
    type: Boolean,
    default: false
  },
  alert: {
    type: Object,
    default: null
  }
})

const emit = defineEmits(['update:modelValue'])

const visible = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value)
})

const alertBrief = computed(() => props.alert?.metadata?.brief || null)

const briefHitRate = computed(() => {
  const brief = alertBrief.value
  return brief?.historicalHitRate || brief?.historical_hit_rate || null
})

const briefGroundingUnavailable = computed(() => alertBrief.value?.grounded === false)

const briefMissingReasonLabel = computed(() => {
  const reason = alertBrief.value?.dataMissingReason || alertBrief.value?.data_missing_reason
  const labels = {
    project_evidence_timeout: '工具取证超时',
    project_evidence_unavailable: '工具取证失败',
    project_evidence_empty: '未返回有效证据',
    missing_project_evidence: '缺少项目证据'
  }
  return labels[reason] || '缺少项目证据'
})

const briefEvidenceTitle = computed(() =>
  briefGroundingUnavailable.value ? '审计锚点' : '证据来源'
)

const briefEvidenceRefs = computed(() => {
  const refs = alertBrief.value?.evidenceRefs || alertBrief.value?.evidence_refs
  if (!Array.isArray(refs)) return []
  return refs
    .map((ref) => ({
      nodeId: ref.nodeId || ref.node_id || '',
      toolName: ref.toolName || ref.tool_name || ref.type || '-',
      source: ref.source || '-',
      provenance: String(ref.provenance || 'DERIVED').toUpperCase(),
      observedAt: ref.observedAt || ref.observed_at || null,
      originalProvenance: ref.originalProvenance || ref.original_provenance || '',
      provenanceWarning: ref.provenanceWarning || ref.provenance_warning || ''
    }))
    .filter((ref) => ref.nodeId)
})

const formatRatioPercent = (value) => {
  const numeric = Number(value)
  if (!Number.isFinite(numeric)) return '-'
  return `${(numeric * 100).toFixed(1)}%`
}

const formatReturnPercent = (value) => {
  const numeric = Number(value)
  if (!Number.isFinite(numeric)) return '-'
  return `${(numeric * 100).toFixed(2)}%`
}

const {
  getAlertTypeName,
  getAlertTypeTag,
  getSeverityName,
  getSeverityType,
  getLifecycleName,
  getLifecycleTag,
  formatPrice,
  formatLargeNumber,
  formatTime,
  formatExplanation,
  getSourceName
} = useAlertPresentation()
</script>

<style scoped lang="scss">
.price-up {
  color: var(--color-up);
  font-weight: 500;
}

.price-down {
  color: var(--color-down);
  font-weight: 500;
}

.no-data {
  color: var(--color-text-tertiary);
  font-weight: 400;
}

.meta-card {
  padding: 12px;
  background: var(--color-bg-hover);
  border-radius: var(--radius-lg);
  border: 1px solid var(--color-border-light);
}

.meta-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 6px 0;
  border-bottom: 1px dashed var(--color-border-light);
}

.meta-row:last-child {
  border-bottom: none;
}

.meta-label {
  font-size: 13px;
  color: var(--color-text-secondary);
  font-weight: 500;
}

.meta-value {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
}

.meta-value.highlight {
  color: var(--color-brand-500);
}

.brief-card {
  padding: 14px;
  background: color-mix(in srgb, var(--color-brand-500) 7%, var(--color-bg-card));
  border: 1px solid color-mix(in srgb, var(--color-brand-500) 24%, var(--color-border-base));
  border-radius: var(--radius-lg);
}

.brief-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.brief-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--color-text-primary);
}

.brief-summary {
  color: var(--color-text-primary);
  line-height: 1.6;
  margin-bottom: 12px;
}

.brief-grounding-warning {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 12px;
  padding: 8px 10px;
  color: var(--color-warning);
  background: var(--color-warning-bg);
  border: 1px solid color-mix(in srgb, var(--color-warning) 34%, var(--color-border-base));
  border-radius: var(--radius-md);
  font-size: 12px;
  font-weight: 600;
}

.brief-metrics {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 12px;
}

.brief-metric {
  padding: 8px;
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-md);
}

.brief-label {
  display: block;
  font-size: 12px;
  color: var(--color-text-secondary);
  margin-bottom: 4px;
}

.brief-value {
  font-size: 14px;
  font-weight: 700;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
}

.brief-recommendation {
  color: var(--color-text-secondary);
  line-height: 1.6;
}

.brief-evidence {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.brief-evidence-title {
  font-size: 12px;
  font-weight: 700;
  color: var(--color-text-secondary);
}

.brief-evidence-row {
  padding: 8px;
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-md);
}

.brief-evidence-row.synthetic {
  border-color: var(--color-warning);
  background: var(--color-warning-bg);
}

.brief-evidence-main {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}

.brief-evidence-node {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--color-text-primary);
  word-break: break-all;
}

.brief-evidence-meta,
.brief-evidence-time,
.brief-evidence-warning {
  font-size: 12px;
  color: var(--color-text-secondary);
  line-height: 1.4;
}

.brief-evidence-warning {
  color: var(--color-warning);
  font-weight: 600;
}

.meta-json {
  margin: 0;
  background: var(--color-bg-hover);
  padding: 10px;
  border-radius: var(--radius-sm);
  font-size: 12px;
  max-height: 200px;
  overflow: auto;
}

.arbitrage-card .arb-route {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 0 12px;
  margin-bottom: 8px;
  border-bottom: 1px dashed var(--color-border-light);
}

.arb-exchange {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  min-width: 90px;
}

.arb-label {
  font-size: 11px;
  color: var(--color-text-secondary);
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

.arb-name {
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text-primary);
}

.arb-price {
  font-size: 13px;
  font-family: var(--font-mono);
  color: var(--color-text-secondary);
}

.arb-arrow {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  font-size: 20px;
  color: var(--color-text-disabled);
}

.arb-spread {
  font-size: 14px;
  font-weight: 700;
  color: var(--color-up);
}

.arb-spread.high-spread {
  color: var(--color-warning);
}

.explanation-card {
  padding: 12px;
  background: var(--color-cognition-bg);
  border-radius: var(--radius-lg);
  border: 1px solid var(--color-cognition-border);
}

.explanation-badge {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
}

.badge-icon {
  font-size: 16px;
}

.badge-text {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-cognition);
}

.explanation-content {
  font-size: 13px;
  line-height: 1.7;
  color: var(--color-text-primary);
}

:deep(.explanation-heading) {
  color: var(--color-cognition);
  font-weight: 700;
}
</style>
