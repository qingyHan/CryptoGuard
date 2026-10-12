<template>
  <el-drawer
    v-model="visible"
    title="智能因果诊断面板 (Why-Engine)"
    size="640px"
    destroy-on-close
    append-to-body
    :before-close="handleClose"
    class="why-engine-drawer"
    modal-class="copilot-drawer-overlay"
  >
    <div
      v-loading="loading"
      element-loading-background="var(--color-bg-overlay)"
      class="drawer-container"
    >
      <!-- 异常或空数据处理 -->
      <div v-if="errorMsg" class="error-state">
        <el-empty :description="errorMsg">
          <template #extra>
            <el-button type="primary" @click="fetchAnalysisData">重新尝试</el-button>
          </template>
        </el-empty>
      </div>

      <div v-else-if="analysisDataState.state === 'success'" class="content-layout">
        <!-- 头部预警摘要简报 -->
        <div class="alert-brief-card">
          <div class="brief-row">
            <span class="symbol-badge">{{ alertRecord.symbol }}</span>
            <el-tag :type="getAlertTypeTag(alertRecord.alertType)" effect="dark" size="small">
              {{ getAlertTypeName(alertRecord.alertType) }}
            </el-tag>
            <span class="time-stamp">{{ formatTime(alertRecord.triggerTime) }}</span>
          </div>
          <div class="brief-message">
            <span class="quote">“</span>
            {{ alertRecord.message }}
            <span class="quote">”</span>
          </div>
          <div v-if="alertBrief" class="auto-brief">
            <div class="auto-brief-summary">{{ alertBrief.summary }}</div>
            <div class="auto-brief-meta">
              <span v-if="briefHitRate">命中率 {{ formatRatioPercent(briefHitRate.winRate) }}</span>
              <span v-if="briefHitRate"
                >30m {{ formatReturnPercent(briefHitRate.avgReturn30m) }}</span
              >
              <span v-if="alertBrief.isAdvisoryOnly !== false">只读建议</span>
            </div>
            <div v-if="briefEvidenceWarnings.length" class="auto-brief-warnings">
              <div
                v-for="evidenceRef in briefEvidenceWarnings"
                :key="evidenceRef.nodeId"
                class="auto-brief-warning"
                :title="evidenceRef.nodeId"
              >
                来源标记已规范化：{{ evidenceRef.originalProvenance || 'UNKNOWN' }} →
                {{ evidenceRef.provenance }}
              </div>
            </div>
          </div>
        </div>

        <details class="evidence-section" data-testid="collection-status">
          <summary>{{ collectionSummary }}</summary>
          <p>仅表示本次查询状态，不代表证据质量或结论已获验证。</p>
          <ul>
            <li v-for="item in collectionRows" :key="item.type">
              {{ getNodeTypeName(item.type) }}：{{ item.label }}
            </li>
          </ul>
        </details>

        <!-- 选项卡导航 -->
        <el-tabs v-model="activeTab" class="custom-tabs">
          <!-- 1. 智能诊断书 -->
          <el-tab-pane name="narrative" label="智能诊断书">
            <div class="tab-content scrollable-area">
              <!-- AI 核心诊断结论 -->
              <div class="narrative-section">
                <div class="section-header">
                  <div class="glow-indicator"></div>
                  <h3>AI 诊断报告</h3>
                </div>
                <div class="narrative-bubble">
                  <p class="summary-paragraph">
                    <span v-for="(chunk, idx) in parsedSummaryChunks" :key="idx">
                      <button
                        v-if="chunk.isRef"
                        type="button"
                        :disabled="!chunk.exists"
                        class="ref-badge"
                        :class="{
                          'is-linked': chunk.exists,
                          'is-active': activeNodeId === chunk.nodeId
                        }"
                        :aria-label="
                          chunk.exists
                            ? `定位到证据 ${chunk.nodeId}`
                            : `证据 ${chunk.nodeId} 当前不可用`
                        "
                        @click="chunk.exists && handleRefClick(chunk.nodeId)"
                        @focus="chunk.exists && handleRefMouseEnter(chunk.nodeId)"
                        @blur="chunk.exists && handleRefMouseLeave(chunk.nodeId)"
                        @mouseenter="chunk.exists && handleRefMouseEnter(chunk.nodeId)"
                        @mouseleave="chunk.exists && handleRefMouseLeave(chunk.nodeId)"
                      >
                        {{ chunk.text }}
                      </button>
                      <span v-else class="text-chunk">{{ chunk.text }}</span>
                    </span>
                  </p>
                </div>
              </div>

              <!-- 判定链条与支撑证据 -->
              <div class="evidence-section">
                <div class="section-header">
                  <div class="glow-indicator purple"></div>
                  <h3>判定链条与支撑证据 (Nodes)</h3>
                </div>

                <div class="evidence-list" ref="evidenceListRef">
                  <div
                    v-for="node in orderedNodes"
                    :key="node.nodeId"
                    class="evidence-card-wrapper"
                  >
                    <EvidenceCard
                      :node="node"
                      :active="activeNodeId === node.nodeId"
                      @mouseenter="handleCardMouseEnter(node.nodeId)"
                      @mouseleave="handleCardMouseLeave"
                    />
                    <!-- 大屏联动按钮 -->
                    <div class="drilldown-bar">
                      <el-button
                        type="primary"
                        plain
                        size="small"
                        class="drilldown-btn"
                        @click.stop="triggerGlobalDrilldown(node)"
                      >
                        <el-icon><Compass /></el-icon>
                        向主屏K线及盘口下钻此帧数据
                      </el-button>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </el-tab-pane>

          <!-- 2. 时序归因流 -->
          <el-tab-pane name="timeline" label="证据时间线">
            <div class="tab-content scrollable-area timeline-area">
              <div class="section-header">
                <div class="glow-indicator blue"></div>
                <h3>证据业务时间</h3>
              </div>
              <el-timeline class="sleek-timeline">
                <el-timeline-item
                  v-for="node in timelineNodes"
                  :key="node.nodeId"
                  :timestamp="formatEvidenceTime(node.evidenceTime)"
                  placement="top"
                  :type="getTimelineType(node.nodeType)"
                  :hollow="true"
                >
                  <button
                    type="button"
                    class="timeline-node-card"
                    :class="{ 'is-active': activeNodeId === node.nodeId }"
                    :aria-label="`定位到证据 ${node.nodeId}`"
                    @click="scrollToEvidenceNode(node.nodeId)"
                  >
                    <span class="timeline-node-header">
                      <span class="timeline-node-title">{{ getNodeTypeName(node.nodeType) }}</span>
                      <span class="timeline-node-id">{{ node.nodeId }}</span>
                    </span>
                    <span class="timeline-node-body">
                      <span class="timeline-desc">{{ getNodeBriefDescription(node) }}</span>
                      <span class="timeline-footer">
                        <span>节点重要程度: {{ (node.relevanceScore * 100).toFixed(0) }}%</span>
                      </span>
                    </span>
                  </button>
                </el-timeline-item>
              </el-timeline>
            </div>
          </el-tab-pane>
        </el-tabs>

        <div class="continuation-panel">
          <div>
            <div class="continuation-title">继续验证这条推理链</div>
            <div class="continuation-description">
              携带告警、Trace ID 与
              {{ orderedNodes.length }} 个证据节点进入多轮协同；关闭对话后仍返回当前追因位置。
            </div>
          </div>
          <el-button type="primary" class="continue-chat-btn" @click="continueInChat">
            <el-icon><ChatDotRound /></el-icon>
            携带证据继续对话
          </el-button>
        </div>

        <!-- ┌─ Active Learning 反馈三按钮（卡 2.8）─┐ -->
        <div class="feedback-panel" v-if="!feedbackSubmitted">
          <div class="feedback-header">
            <div class="glow-indicator green"></div>
            <h3>你的判断（用于驱动 Active Learning）</h3>
          </div>
          <div class="feedback-actions">
            <el-button
              :type="verdict === 'ACCEPT' ? 'success' : 'default'"
              :plain="verdict !== 'ACCEPT'"
              size="small"
              class="verdict-btn accept"
              @click="setVerdict('ACCEPT')"
              >接纳</el-button
            >
            <el-button
              :type="verdict === 'REJECT' ? 'danger' : 'default'"
              :plain="verdict !== 'REJECT'"
              size="small"
              class="verdict-btn reject"
              @click="setVerdict('REJECT')"
              >否决</el-button
            >
            <el-button
              :type="verdict === 'UNSURE' ? 'warning' : 'default'"
              :plain="verdict !== 'UNSURE'"
              size="small"
              class="verdict-btn unsure"
              @click="setVerdict('UNSURE')"
              >? 存疑</el-button
            >
          </div>
          <el-input
            v-model="rationale"
            type="textarea"
            :rows="2"
            placeholder="（可选）一句话说明你的判断依据，将进入再训练样本池"
            maxlength="200"
            show-word-limit
            class="rationale-input"
          />
          <div class="feedback-submit-row">
            <span class="hint-text">你的反馈每周会进入模型再训练评估</span>
            <el-button
              type="primary"
              size="small"
              :disabled="!verdict"
              :loading="submitting"
              @click="submitVerdict"
              >提交反馈</el-button
            >
          </div>
        </div>
        <div v-else class="feedback-submitted">
          <el-icon class="check-icon"><Check /></el-icon>
          <span
            >感谢反馈 — 已记录为 <strong>{{ verdict }}</strong
            >，将进入下周再训练评估</span
          >
        </div>

        <!-- 底部审计面板 -->
        <div class="audit-footer">
          <div class="audit-row">
            <span class="label">推理模型:</span>
            <el-tag size="small" type="info" class="model-tag">{{
              analysisData.model || 'DeepSeek-R1'
            }}</el-tag>
          </div>
          <div class="audit-row">
            <span class="label">执行路径:</span>
            <el-tag
              size="small"
              :type="
                (analysisData.execution_path || analysisData.executionPath) === 'SIDECAR'
                  ? 'success'
                  : 'warning'
              "
            >
              {{
                (analysisData.execution_path || analysisData.executionPath) === 'SIDECAR'
                  ? '认知引擎'
                  : (analysisData.execution_path || analysisData.executionPath) ===
                      'DETERMINISTIC_FALLBACK'
                    ? '确定性降级'
                    : '路径未知'
              }}
            </el-tag>
            <span
              v-if="analysisData.degraded_reason || analysisData.degradedReason"
              class="degraded-reason"
            >
              原因：{{ analysisData.degraded_reason || analysisData.degradedReason }}
            </span>
          </div>
          <div class="audit-row font-mono">
            <span
              >时延:
              <strong class="text-glow"
                >{{ analysisData.latency_ms || analysisData.latencyMs || 0 }}ms</strong
              ></span
            >
            <span
              >输入 Token:
              <strong class="text-glow">{{
                analysisData.tokens_in || analysisData.tokensIn || 0
              }}</strong></span
            >
            <span
              >输出 Token:
              <strong class="text-glow">{{
                analysisData.tokens_out || analysisData.tokensOut || 0
              }}</strong></span
            >
          </div>
          <div class="audit-row border-top">
            <span
              class="correlation-id"
              :title="analysisData.correlation_id || analysisData.correlationId"
            >
              Trace ID: {{ analysisData.correlation_id || analysisData.correlationId || '-' }}
            </span>
            <el-button link size="small" class="copy-btn" @click="copyTraceId"> 复制 ID </el-button>
          </div>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<script setup>
import { ref, watch, computed, nextTick, onBeforeUnmount } from 'vue'
import { createDataState, DATA_STATES } from '@/utils/dataState'
import {
  parseCaseSimilarity,
  parseCaseOutcome,
  parseEvidenceMarketLocation,
  parseEvidenceTime,
  parseModelPredictionEvidence
} from '@/contracts/cognition'
import { formatDateTime } from '@/utils/datetime'
import { getWhyAnalysis, trackKpiEvent, submitFeedback } from '@/api/cognition'
import { useAlertPresentation } from '@/composables/useAlertPresentation'
import { devError } from '@/utils/devLog'
import EvidenceCard from './EvidenceCard.vue'
import { Compass, Check, ChatDotRound } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'

// KPI 埋点：记录用户从看到告警到看完证据的耗时分布
// 用于计算"告警→决策耗时下降 ≥ 30%"的退出门指标
let drawerOpenTs = 0

const props = defineProps({
  modelValue: {
    type: Boolean,
    required: true
  },
  alertRecord: {
    type: Object,
    default: null
  }
})

const emit = defineEmits(['update:modelValue', 'focus-market-event', 'continue-chat'])

const visible = computed({
  get: () => props.modelValue,
  set: (val) => emit('update:modelValue', val)
})

let appWasInert = false

const isolateApplicationBackground = (isOpen) => {
  if (typeof document === 'undefined') return
  const appRoot = document.getElementById('app')
  if (!appRoot) return
  if (isOpen) {
    appWasInert = appRoot.inert
    appRoot.inert = true
    return
  }
  appRoot.inert = appWasInert
}

onBeforeUnmount(() => isolateApplicationBackground(false))

const { getAlertTypeName, getAlertTypeTag, formatTime } = useAlertPresentation()

// 状态声明
const loading = ref(false)
const analysisData = ref(null)
const collectionRows = computed(() => {
  const statuses = analysisData.value?.collection_status ?? analysisData.value?.collectionStatus
  const labels = {
    RETURNED: '已返回数据（待核验）',
    EMPTY: '查询完成，无匹配数据',
    UNAVAILABLE: '来源不可用',
    TIMEOUT: '查询超时',
    BUSY: '查询资源繁忙'
  }
  return [
    'KLINE_SNAPSHOT',
    'ORDERBOOK_SNAPSHOT',
    'TRADE_BURST',
    'ON_CHAIN_EVENT',
    'FEATURE',
    'CASE_HISTORY',
    'MODEL_PREDICTION',
    'PRICE_ANOMALY'
  ].map((type) => {
    const status = statuses?.[type]
    return { type, status, label: labels[status] || '收集状态未知' }
  })
})
const collectionSummary = computed(() => {
  const incomplete = collectionRows.value.filter(
    ({ status }) => status !== 'RETURNED' && status !== 'EMPTY'
  ).length
  return incomplete ? `证据收集：${incomplete} 路不可用或状态未知` : '证据收集：查询已完成'
})
const errorMsg = ref('')
const analysisDataState = computed(() =>
  createDataState({
    state: loading.value
      ? DATA_STATES.LOADING
      : errorMsg.value
        ? DATA_STATES.ERROR
        : analysisData.value
          ? DATA_STATES.SUCCESS
          : DATA_STATES.EMPTY,
    data: analysisData.value,
    errorCode: errorMsg.value ? 'why_analysis_unavailable' : null,
    retryable: Boolean(errorMsg.value)
  })
)
const activeTab = ref('narrative')
const activeNodeId = ref('')
const evidenceListRef = ref(null)
const alertBrief = computed(() => props.alertRecord?.metadata?.brief || null)
const briefHitRate = computed(() => {
  const brief = alertBrief.value
  return brief?.historicalHitRate || brief?.historical_hit_rate || null
})

// ┌─ Active Learning 反馈状态（卡 2.8）─┐
const verdict = ref('') // ACCEPT | REJECT | UNSURE
const rationale = ref('')
const submitting = ref(false)
const feedbackSubmitted = ref(false)
const alertOpenedTs = ref(0) // 用于计算 readTime → decisionTime 间隔

// 同步失效旧会话，避免旧响应在 prop 更新与 watcher 刷新之间写入新预警。
let contextVersion = 0
let analysisRequest = 0
let disposed = false
watch(
  [visible, () => props.alertRecord?.id ?? props.alertRecord?.alertId],
  () => {
    contextVersion += 1
    analysisRequest += 1
    loading.value = false
    if (!visible.value) return
    analysisData.value = null
    errorMsg.value = ''
    activeNodeId.value = ''
    activeTab.value = 'narrative'
    verdict.value = ''
    rationale.value = ''
    feedbackSubmitted.value = false
    submitting.value = false
    alertOpenedTs.value = visible.value ? Date.now() : 0
  },
  { flush: 'sync' }
)
onBeforeUnmount(() => {
  disposed = true
  contextVersion += 1
  analysisRequest += 1
})

// 监听预警记录变更
watch(
  [visible, () => props.alertRecord?.id ?? props.alertRecord?.alertId],
  ([isOpen, alertId]) => {
    if (alertId != null && isOpen) {
      fetchAnalysisData()
    }
  },
  { immediate: true }
)

// 监听弹窗开启
watch(visible, (isOpen) => {
  isolateApplicationBackground(isOpen)
  if (isOpen && props.alertRecord) {
    // 用户查看告警追因
    drawerOpenTs = Date.now()
    alertOpenedTs.value = drawerOpenTs
    trackKpiEvent({
      eventType: 'alert_view',
      alertId: props.alertRecord.id ?? props.alertRecord.alertId,
      symbol: props.alertRecord.symbol,
      extra: JSON.stringify(
        buildEvidenceAuditExtra({
          interaction: 'DRAWER_OPEN',
          hasVerdict: false
        })
      )
    })
  } else if (!isOpen) {
    // 被动关闭只记录查看时长，不属于决策反馈。
    if (drawerOpenTs && props.alertRecord) {
      trackKpiEvent({
        eventType: 'alert_view_duration',
        alertId: props.alertRecord.id ?? props.alertRecord.alertId,
        symbol: props.alertRecord.symbol,
        latencyMs: Date.now() - drawerOpenTs,
        extra: JSON.stringify(
          buildEvidenceAuditExtra({
            interaction: 'DRAWER_CLOSE',
            hasVerdict: false
          })
        )
      })
    }
    drawerOpenTs = 0
    // 重置状态
    analysisData.value = null
    errorMsg.value = ''
    activeNodeId.value = ''
    verdict.value = ''
    rationale.value = ''
    feedbackSubmitted.value = false
    submitting.value = false
  }
})

// 获取 Why 分析数据
async function fetchAnalysisData() {
  const alertId = props.alertRecord?.id ?? props.alertRecord?.alertId
  if (disposed || !visible.value || alertId == null || String(alertId).trim() === '') return
  const request = ++analysisRequest
  loading.value = true
  errorMsg.value = ''
  analysisData.value = null
  try {
    const res = await getWhyAnalysis(alertId)
    if (disposed || request !== analysisRequest) return
    if (res && res.data) {
      analysisData.value = res.data
    } else if (res) {
      analysisData.value = res
    } else {
      errorMsg.value = '因果分析服务未返回有效载荷。'
    }
  } catch (err) {
    if (disposed || request !== analysisRequest) return
    devError('获取追因报告失败:', err)
    errorMsg.value = err.message || '获取认知追因报告失败，请检查服务状态。'
  } finally {
    if (!disposed && request === analysisRequest) loading.value = false
  }
}

// 关闭处理
const handleClose = (done) => {
  done()
}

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

// 判定链条节点排序 (按照相关度从高到低排序)
const orderedNodes = computed(() => {
  const nodes = Array.isArray(analysisData.value?.nodes) ? analysisData.value.nodes : []
  return [...nodes].sort((a, b) => b.relevanceScore - a.relevanceScore)
})

// 按业务时间排序，未知时间置后；时间先后不代表因果关系。
const timelineNodes = computed(() => {
  const nodes = Array.isArray(analysisData.value?.nodes) ? analysisData.value.nodes : []
  return nodes
    .map((node) => ({ ...node, evidenceTime: parseEvidenceTime(node) }))
    .sort((a, b) => (a.evidenceTime.start ?? Infinity) - (b.evidenceTime.start ?? Infinity))
})

const formatEvidenceTime = ({ start, end, label }) => {
  if (start === null) return label
  const range =
    start === end ? formatDateTime(start) : `${formatDateTime(start)} 至 ${formatDateTime(end)}`
  return `${label}（本地）：${range}`
}

const normalizeProvenance = (value) => {
  const normalized = String(value || 'UNKNOWN').toUpperCase()
  return ['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN'].includes(normalized)
    ? normalized
    : 'UNKNOWN'
}

const getTraceId = () =>
  analysisData.value?.correlation_id || analysisData.value?.correlationId || null

const normalizeTracePart = (value, fallback) => {
  const text = String(value || fallback || '').trim()
  return text.replace(/[^A-Za-z0-9_.-]/g, '_') || fallback
}

const getAlertTraceAnchorId = () => props.alertRecord?.alertId || props.alertRecord?.id || 'unknown'

const getDecisionTraceId = () => {
  const alertId = normalizeTracePart(getAlertTraceAnchorId(), 'unknown')
  return `alert:${alertId}`
}

const getDecisionTriggerTimestamp = () => {
  const parsed = Date.parse(props.alertRecord?.triggerTime || '')
  if (Number.isFinite(parsed)) {
    return parsed
  }
  return alertOpenedTs.value || Date.now()
}

const getBriefEvidenceRefs = () =>
  alertBrief.value?.evidenceRefs || alertBrief.value?.evidence_refs || []

const briefEvidenceRefs = computed(() => {
  const refs = getBriefEvidenceRefs()
  if (!Array.isArray(refs)) return []
  return refs
    .map((ref) => {
      const nodeId = ref?.nodeId || ref?.node_id || ''
      return {
        nodeId,
        provenance: normalizeProvenance(ref?.provenance || 'UNKNOWN'),
        originalProvenance: ref?.originalProvenance || ref?.original_provenance || '',
        provenanceWarning: ref?.provenanceWarning || ref?.provenance_warning || ''
      }
    })
    .filter((ref) => ref.nodeId)
})

const briefEvidenceWarnings = computed(() =>
  briefEvidenceRefs.value.filter((ref) => ref.provenanceWarning)
)

const buildEvidenceAuditExtra = (extra = {}) => {
  const nodes = orderedNodes.value
  const counts = nodes.reduce(
    (acc, node) => {
      const provenance = normalizeProvenance(node.provenance)
      acc[provenance] = (acc[provenance] || 0) + 1
      return acc
    },
    { OBSERVED: 0, DERIVED: 0, SYNTHETIC: 0, UNKNOWN: 0 }
  )

  return {
    ...extra,
    traceId: getTraceId(),
    decisionTraceId: getDecisionTraceId(),
    decisionTriggerTimestamp: getDecisionTriggerTimestamp(),
    model: analysisData.value?.model || null,
    evidenceCount: nodes.length,
    observedEvidenceCount: counts.OBSERVED || 0,
    derivedEvidenceCount: counts.DERIVED || 0,
    syntheticEvidenceCount: counts.SYNTHETIC || 0,
    unknownEvidenceCount: counts.UNKNOWN || 0,
    nodeIds: nodes.map((node) => node.nodeId).filter(Boolean),
    briefEvidenceNodeIds: briefEvidenceRefs.value.map((ref) => ref.nodeId)
  }
}

// AI 摘要切片解析器
const parsedSummaryChunks = computed(() => {
  const summary = analysisData.value?.summary
  const nodes = analysisData.value?.nodes || []
  if (!summary) return []

  // 精准正则匹配形如 [node-1] 或 [kline-5] 的引用标志
  const regex = /(\[[a-zA-Z0-9_-]+\])/g
  const parts = summary.split(regex)

  return parts.map((part) => {
    if (part.startsWith('[') && part.endsWith(']')) {
      const nodeId = part.slice(1, -1)
      const foundNode = nodes.find((n) => n.nodeId === nodeId)
      return {
        isRef: true,
        text: part,
        nodeId,
        nodeType: foundNode?.nodeType || 'FEATURE',
        exists: !!foundNode
      }
    }
    return {
      isRef: false,
      text: part
    }
  })
})

// 交互下钻与高亮处理 (引用标签 Hover/Click 联动)
const handleRefClick = (nodeId) => {
  scrollToEvidenceNode(nodeId)
}

const handleRefMouseEnter = (nodeId) => {
  activeNodeId.value = nodeId
}

const handleRefMouseLeave = (nodeId) => {
  if (activeNodeId.value === nodeId) {
    activeNodeId.value = ''
  }
}

// 证据卡片自身 Hover 联动
const handleCardMouseEnter = (nodeId) => {
  activeNodeId.value = nodeId
}

const handleCardMouseLeave = () => {
  activeNodeId.value = ''
}

// 滚动定位到指定证据节点
const scrollToEvidenceNode = (nodeId) => {
  activeTab.value = 'narrative'
  activeNodeId.value = nodeId
  nextTick(() => {
    const el = document.getElementById(`evidence-card-${nodeId}`)
    if (el) {
      const reduceMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches === true
      el.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'center' })
      if (reduceMotion) return
      // 触发一次呼吸微动画
      el.classList.add('pulse-glow')
      setTimeout(() => {
        el.classList.remove('pulse-glow')
      }, 1000)
    }
  })
}

// 触发向外大屏的关联下钻
const triggerGlobalDrilldown = (node) => {
  const location = parseEvidenceMarketLocation(node, props.alertRecord?.symbol)
  if (!location) {
    ElMessage.warning('该证据缺少明确的交易对或业务时间，无法定位行情')
    return
  }
  const { timestamp, symbol } = location

  // 父工作台负责把证据坐标转换为真实路由或主屏定位动作。
  emit('focus-market-event', {
    timestamp,
    symbol,
    nodeId: node.nodeId,
    nodeType: node.nodeType,
    payload: node.payload,
    alertId: props.alertRecord?.alertId || props.alertRecord?.id
  })

  trackKpiEvent({
    eventType: 'evidence_drilldown',
    alertId: props.alertRecord?.id ?? props.alertRecord?.alertId,
    symbol,
    extra: JSON.stringify(
      buildEvidenceAuditExtra({
        nodeId: node.nodeId,
        nodeType: node.nodeType,
        provenance: normalizeProvenance(node.provenance)
      })
    )
  })
}

/**
 * 把当前追因报告压缩为可审计的对话上下文，不传递大体积证据 payload。
 */
const continueInChat = () => {
  const alertId = props.alertRecord?.alertId || props.alertRecord?.id
  const traceId = analysisData.value?.correlation_id || analysisData.value?.correlationId || ''
  const evidenceNodeIds = orderedNodes.value.map((node) => node.nodeId)
  const evidenceText = evidenceNodeIds.length ? evidenceNodeIds.join('、') : '无可用证据节点'

  emit('continue-chat', {
    alertId,
    symbol: props.alertRecord?.symbol || 'BTCUSDT',
    traceId,
    evidenceNodeIds,
    contextLabel: `来自智能追因 · ${props.alertRecord?.symbol || '未知交易对'}${traceId ? ` · Trace ${traceId}` : ''}`,
    message: `请基于预警 ${alertId || '未知 ID'} 的智能追因结果继续深度诊断。当前 Trace ID：${traceId || '未提供'}；证据节点：${evidenceText}。请先复核这些证据的时效性与一致性，再给出只读的风险判断和下一步验证建议。`
  })
}

// 辅助方法：节点类型中文名称与分类映射
const getNodeTypeName = (type) => {
  const map = {
    MARKET_EVENT: '突发预警',
    KLINE_SNAPSHOT: 'K线快照',
    ORDERBOOK_SNAPSHOT: '盘口深度',
    TRADE_BURST: '成交脉冲',
    ON_CHAIN_EVENT: '巨鲸链上',
    MACRO_CLOCK: '宏观时钟',
    FEATURE: '量化特征',
    CASE_HISTORY: '相似案例',
    MODEL_PREDICTION: '模型预测'
  }
  return map[type] || type
}

const getNodeBriefDescription = (node) => {
  if (!node.payload) return '无详情载荷'
  try {
    const payloadObj = typeof node.payload === 'string' ? JSON.parse(node.payload) : node.payload

    switch (node.nodeType) {
      case 'MARKET_EVENT':
        return `市场事件：${payloadObj.message || '检测到异动'}`
      case 'KLINE_SNAPSHOT':
        if (Array.isArray(payloadObj) && payloadObj.length > 0) {
          const first = payloadObj[0]
          const last = payloadObj[payloadObj.length - 1]
          const diff = ((Number(last.close) - Number(first.open)) / Number(first.open)) * 100
          return `K线价格区间浮动：${diff >= 0 ? '+' : ''}${diff.toFixed(2)}% (样本数: ${payloadObj.length})`
        }
        return 'K线局部价格异动窗口快照'
      case 'ORDERBOOK_SNAPSHOT': {
        const bids = payloadObj.bids || []
        const asks = payloadObj.asks || []
        const bidVol = bids.reduce((s, x) => s + Number(x[1] || 0), 0)
        const askVol = asks.reduce((s, x) => s + Number(x[1] || 0), 0)
        const imbalance = bidVol + askVol !== 0 ? ((bidVol - askVol) / (bidVol + askVol)) * 100 : 0
        return `盘口深度：挂单买卖失衡率 ${imbalance.toFixed(1)}%`
      }
      case 'TRADE_BURST':
        if (Array.isArray(payloadObj)) {
          const totalVol = payloadObj.reduce((s, x) => s + Number(x.q || 0), 0)
          return `秒级爆量成交：突发成交 ${payloadObj.length} 笔，累计交易量 ${totalVol.toFixed(2)}`
        }
        return '特定时间窗口微秒级密集爆量成交记录'
      case 'ON_CHAIN_EVENT':
        if (Array.isArray(payloadObj) && payloadObj[0]) {
          const tx = payloadObj[0]
          return `链上转移：巨鲸钱包地址划转 ${tx.amount} ${tx.asset}`
        }
        return '巨额加密资产链上转移事件'
      case 'CASE_HISTORY': {
        const similarity = parseCaseSimilarity(payloadObj)
        const outcome = parseCaseOutcome(payloadObj)
        const outcomeText =
          outcome.value !== null
            ? `${outcome.value >= 0 ? '+' : ''}${(outcome.value * 100).toFixed(2)}%`
            : outcome.label
        const similarityText =
          similarity === null
            ? '相似度未知'
            : `L2 距离映射分数 ${similarity.toFixed(4)}（不是胜率）`
        return `相似案例：${similarityText}，事后 30min 浮动 ${outcomeText}`
      }
      case 'MODEL_PREDICTION': {
        const prediction = parseModelPredictionEvidence(payloadObj)
        return `模型信号：${prediction.modelName}；${prediction.label}；记录分数 ${prediction.scoreText}；${prediction.scoreDescription}`
      }
      default:
        return '数据流因子节点证据载荷'
    }
  } catch (e) {
    return '载荷数据解析错误'
  }
}

const getTimelineType = (type) => {
  const map = {
    MARKET_EVENT: 'danger',
    KLINE_SNAPSHOT: 'primary',
    ORDERBOOK_SNAPSHOT: 'success',
    TRADE_BURST: 'warning',
    ON_CHAIN_EVENT: 'info',
    CASE_HISTORY: 'warning',
    MODEL_PREDICTION: 'danger'
  }
  return map[type] || ''
}

// ┌─ Active Learning 反馈提交（卡 2.8）─┐
const setVerdict = (v) => {
  verdict.value = v
}

const submitVerdict = async () => {
  if (
    disposed ||
    !visible.value ||
    submitting.value ||
    feedbackSubmitted.value ||
    !verdict.value ||
    !props.alertRecord
  ) {
    return
  }
  const alertIdRaw = props.alertRecord.alertId || props.alertRecord.id
  if (!alertIdRaw) {
    ElMessage.warning('告警 ID 缺失，无法提交反馈')
    return
  }
  submitting.value = true
  const context = contextVersion
  const symbol = props.alertRecord.symbol
  const openedTs = alertOpenedTs.value
  const auditExtra = JSON.stringify(
    buildEvidenceAuditExtra({ verdict: verdict.value, hasRationale: !!rationale.value })
  )
  try {
    const now = new Date()
    const alertTime = props.alertRecord.triggerTime
      ? new Date(props.alertRecord.triggerTime)
      : new Date(alertOpenedTs.value)
    const readTime = new Date(alertOpenedTs.value || now.getTime())
    const toIsoLocal = (d) => {
      const pad = (n) => String(n).padStart(2, '0')
      return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
    }
    await submitFeedback({
      alertId: String(alertIdRaw),
      symbol: props.alertRecord.symbol,
      alertTime: toIsoLocal(alertTime),
      readTime: toIsoLocal(readTime),
      decisionTime: toIsoLocal(now),
      decisionAction: verdict.value,
      userFeedback: rationale.value || ''
    })
    // 同时打 KPI 埋点（区分"看了"和"看了并决策"）
    trackKpiEvent({
      eventType: 'alert_action',
      alertId: alertIdRaw,
      symbol,
      latencyMs: Date.now() - openedTs,
      extra: auditExtra
    })
    if (disposed || context !== contextVersion) return
    feedbackSubmitted.value = true
    ElMessage.success('反馈已提交，将进入下周再训练评估池')
  } catch (err) {
    if (disposed || context !== contextVersion) return
    devError('反馈提交失败', err)
    ElMessage.error(err?.message || '反馈提交失败')
  } finally {
    if (!disposed && context === contextVersion) submitting.value = false
  }
}

// 复制 Trace ID
const copyTraceId = () => {
  const traceId = analysisData.value?.correlation_id || analysisData.value?.correlationId
  if (!traceId) return
  navigator.clipboard
    .writeText(traceId)
    .then(() => ElMessage.success('Trace ID 已复制到剪贴板'))
    .catch(() => ElMessage.error('复制失败，请手动选择复制'))
}
</script>

<style scoped lang="scss" src="./WhyDrawer.scss"></style>
