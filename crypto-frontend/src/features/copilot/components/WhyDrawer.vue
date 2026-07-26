<template>
  <el-drawer
    v-model="visible"
    title="智能因果诊断面板 (Why-Engine)"
    size="640px"
    destroy-on-close
    :before-close="handleClose"
    class="why-engine-drawer"
  >
    <div
      v-loading="loading"
      element-loading-background="rgba(15, 23, 42, 0.85)"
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

      <div v-else-if="!loading && analysisData" class="content-layout">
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
                      <el-tag
                        v-if="chunk.isRef"
                        :type="getNodeTypeTag(chunk.nodeType)"
                        size="small"
                        class="ref-badge"
                        :class="{
                          'is-linked': chunk.exists,
                          'is-active': activeNodeId === chunk.nodeId
                        }"
                        @click="chunk.exists && handleRefClick(chunk.nodeId)"
                        @mouseenter="chunk.exists && handleRefMouseEnter(chunk.nodeId)"
                        @mouseleave="chunk.exists && handleRefMouseLeave(chunk.nodeId)"
                      >
                        {{ chunk.text }}
                      </el-tag>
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
                        @click="triggerGlobalDrilldown(node)"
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
          <el-tab-pane name="timeline" label="时序归因流">
            <div class="tab-content scrollable-area timeline-area">
              <div class="section-header">
                <div class="glow-indicator blue"></div>
                <h3>因果时间轴 (Causal Timeline)</h3>
              </div>
              <el-timeline class="sleek-timeline">
                <el-timeline-item
                  v-for="node in timelineNodes"
                  :key="node.nodeId"
                  :timestamp="formatTime(node.createdAt)"
                  placement="top"
                  :type="getTimelineType(node.nodeType)"
                  :hollow="true"
                >
                  <div
                    class="timeline-node-card"
                    :class="{ 'is-active': activeNodeId === node.nodeId }"
                    @click="scrollToEvidenceNode(node.nodeId)"
                  >
                    <div class="timeline-node-header">
                      <span class="timeline-node-title">{{ getNodeTypeName(node.nodeType) }}</span>
                      <span class="timeline-node-id">{{ node.nodeId }}</span>
                    </div>
                    <div class="timeline-node-body">
                      <p class="timeline-desc">{{ getNodeBriefDescription(node) }}</p>
                      <div class="timeline-footer">
                        <span>相关系数: {{ (node.relevanceScore * 100).toFixed(0) }}%</span>
                      </div>
                    </div>
                  </div>
                </el-timeline-item>
              </el-timeline>
            </div>
          </el-tab-pane>
        </el-tabs>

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
              >✓ 接纳</el-button
            >
            <el-button
              :type="verdict === 'REJECT' ? 'danger' : 'default'"
              :plain="verdict !== 'REJECT'"
              size="small"
              class="verdict-btn reject"
              @click="setVerdict('REJECT')"
              >✗ 否决</el-button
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
            <el-button type="text" size="small" class="copy-btn" @click="copyTraceId">
              复制 ID
            </el-button>
          </div>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<script setup>
import { ref, watch, computed, nextTick } from 'vue'
import { getWhyAnalysis, trackKpiEvent, submitFeedback } from '@/api/cognition'
import { useAlertPresentation } from '@/composables/useAlertPresentation'
import { devError } from '@/utils/devLog'
import EvidenceCard from './EvidenceCard.vue'
import { Compass, Check } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'

// [卡 1.10] KPI 埋点：记录用户从看到告警到看完证据的耗时分布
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

const emit = defineEmits(['update:modelValue', 'focus-market-event'])

const visible = computed({
  get: () => props.modelValue,
  set: (val) => emit('update:modelValue', val)
})

const { getAlertTypeName, getAlertTypeTag, formatTime } = useAlertPresentation()

// 状态声明
const loading = ref(false)
const analysisData = ref(null)
const errorMsg = ref('')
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

// 监听预警记录变更
watch(
  () => props.alertRecord,
  (newRecord) => {
    if (newRecord && visible.value) {
      fetchAnalysisData()
    }
  },
  { immediate: true }
)

// 监听弹窗开启
watch(visible, (isOpen) => {
  if (isOpen && props.alertRecord) {
    // [卡 1.10] 用户查看告警追因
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
    fetchAnalysisData()
  } else if (!isOpen) {
    // [P4-6] Passive close is view-duration telemetry, not decision feedback.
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
  if (!props.alertRecord?.id) return
  loading.value = true
  errorMsg.value = ''
  analysisData.value = null
  try {
    const res = await getWhyAnalysis(props.alertRecord.id)
    if (res && res.data) {
      analysisData.value = res.data
    } else if (res) {
      analysisData.value = res
    } else {
      errorMsg.value = '因果分析服务未返回有效载荷。'
    }
  } catch (err) {
    devError('获取追因报告失败:', err)
    errorMsg.value = err.message || '获取认知追因报告失败，请检查服务状态。'
  } finally {
    loading.value = false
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
  const nodes = analysisData.value?.nodes || []
  return [...nodes].sort((a, b) => b.relevanceScore - a.relevanceScore)
})

// 时序归因轴节点排序 (按照时间从早到晚排序)
const timelineNodes = computed(() => {
  const nodes = analysisData.value?.nodes || []
  return [...nodes].sort(
    (a, b) => new Date(a.createdAt).getTime() - new Date(b.createdAt).getTime()
  )
})

const normalizeProvenance = (value) => String(value || 'OBSERVED').toUpperCase()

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
        provenance: normalizeProvenance(ref?.provenance || 'DERIVED'),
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
    { OBSERVED: 0, DERIVED: 0, SYNTHETIC: 0 }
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
      el.scrollIntoView({ behavior: 'smooth', block: 'center' })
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
  const timestamp = props.alertRecord?.triggerTime || node.createdAt
  const symbol = props.alertRecord?.symbol || 'BTCUSDT'

  // 1. 发射 Vue 组件事件
  emit('focus-market-event', {
    timestamp,
    symbol,
    nodeId: node.nodeId,
    nodeType: node.nodeType,
    payload: node.payload
  })

  // 2. 同时分发全局 window 级 CustomEvent，确保深埋嵌套的其他图表直接响应
  const event = new CustomEvent('focus-market-event', {
    detail: {
      timestamp,
      symbol,
      nodeId: node.nodeId,
      nodeType: node.nodeType,
      payload: node.payload
    }
  })
  window.dispatchEvent(event)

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

  ElMessage({
    message: `已分发大屏坐标对齐信号 [${node.nodeId}]，主屏 K 线及盘口已同步锚定。`,
    type: 'success',
    duration: 3000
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
      case 'CASE_HISTORY':
        return `相似案例：余弦相似度 ${(node.relevanceScore * 100).toFixed(0)}%，事后 30min 浮动 ${payloadObj.postOutcomePct || 0}%`
      case 'MODEL_PREDICTION':
        return `量化AI预测：模型判定下一周期趋势为【${payloadObj.direction === 'UP' ? '看涨 (UP)' : '看跌 (DOWN)'}】，置信度 ${((payloadObj.confidence || 0.5) * 100).toFixed(0)}%`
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

const getNodeTypeTag = (type) => {
  const map = {
    MARKET_EVENT: 'danger',
    KLINE_SNAPSHOT: 'primary',
    ORDERBOOK_SNAPSHOT: 'success',
    TRADE_BURST: 'warning',
    ON_CHAIN_EVENT: 'info',
    MACRO_CLOCK: '',
    FEATURE: 'info',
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
  if (!verdict.value || !props.alertRecord) {
    return
  }
  const alertIdRaw = props.alertRecord.alertId || props.alertRecord.id
  if (!alertIdRaw) {
    ElMessage.warning('告警 ID 缺失，无法提交反馈')
    return
  }
  submitting.value = true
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
    feedbackSubmitted.value = true
    // 同时打 KPI 埋点（区分"看了"和"看了并决策"）
    trackKpiEvent({
      eventType: 'alert_action',
      alertId: alertIdRaw,
      symbol: props.alertRecord.symbol,
      latencyMs: Date.now() - alertOpenedTs.value,
      extra: JSON.stringify(
        buildEvidenceAuditExtra({
          verdict: verdict.value,
          hasRationale: !!rationale.value
        })
      )
    })
    ElMessage.success('反馈已提交，将进入下周再训练评估池')
  } catch (err) {
    devError('反馈提交失败', err)
    ElMessage.error(err?.message || '反馈提交失败')
  } finally {
    submitting.value = false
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

<style scoped lang="scss">
.drawer-container {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: linear-gradient(135deg, rgba(10, 15, 30, 0.95) 0%, rgba(20, 25, 45, 0.9) 100%);
  color: #cbd5e1;
  overflow: hidden;
}

.content-layout {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.error-state {
  height: 100%;
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 40px;
}

/* 预警摘要卡 */
.alert-brief-card {
  padding: 16px 20px;
  background: rgba(30, 41, 59, 0.35);
  border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  backdrop-filter: blur(12px);

  .brief-row {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-bottom: 8px;

    .symbol-badge {
      font-size: 14px;
      font-weight: 700;
      color: #f8fafc;
      background: rgba(192, 132, 252, 0.15);
      border: 1px solid rgba(192, 132, 252, 0.3);
      padding: 2px 8px;
      border-radius: 4px;
    }

    .time-stamp {
      font-size: 12px;
      color: #64748b;
      margin-left: auto;
    }
  }

  .brief-message {
    font-size: 13px;
    color: #94a3b8;
    line-height: 1.5;
    position: relative;
    padding: 0 10px;

    .quote {
      font-family: Georgia, serif;
      font-size: 20px;
      color: rgba(192, 132, 252, 0.4);
      line-height: 0;
      vertical-align: middle;
    }
  }

  .auto-brief {
    margin-top: 12px;
    padding: 10px 12px;
    background: rgba(15, 23, 42, 0.42);
    border: 1px solid rgba(96, 165, 250, 0.22);
    border-radius: 8px;
  }

  .auto-brief-summary {
    color: #dbeafe;
    font-size: 13px;
    line-height: 1.55;
  }

  .auto-brief-meta {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 8px;

    span {
      color: #93c5fd;
      font-size: 12px;
      background: rgba(59, 130, 246, 0.12);
      border: 1px solid rgba(59, 130, 246, 0.18);
      border-radius: 4px;
      padding: 2px 6px;
    }
  }

  .auto-brief-warnings {
    display: grid;
    gap: 6px;
    margin-top: 8px;
  }

  .auto-brief-warning {
    width: fit-content;
    max-width: 100%;
    color: #fbbf24;
    font-size: 12px;
    line-height: 1.45;
    background: rgba(251, 191, 36, 0.08);
    border: 1px solid rgba(251, 191, 36, 0.24);
    border-radius: 6px;
    padding: 4px 8px;
    overflow-wrap: anywhere;
  }
}

/* 自定义 Tabs 样式 */
.custom-tabs {
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;

  :deep(.el-tabs__header) {
    margin: 0;
    background: rgba(15, 23, 42, 0.4);
    border-bottom: 1px solid rgba(255, 255, 255, 0.05);
    padding: 0 20px;
  }

  :deep(.el-tabs__nav-wrap::after) {
    background-color: transparent;
  }

  :deep(.el-tabs__item) {
    color: #64748b;
    font-weight: 500;
    height: 48px;
    line-height: 48px;

    &.is-active {
      color: #c084fc;
      font-weight: 700;
    }
  }

  :deep(.el-tabs__active-bar) {
    background-color: #c084fc;
  }

  :deep(.el-tabs__content) {
    flex: 1;
    overflow: hidden;
  }

  :deep(.el-tab-pane) {
    height: 100%;
  }
}

.tab-content {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.scrollable-area {
  flex: 1;
  overflow-y: auto;
  padding: 20px;
  box-sizing: border-box;

  /* 隐藏滚动条 */
  &::-webkit-scrollbar {
    width: 6px;
  }
  &::-webkit-scrollbar-thumb {
    background: rgba(255, 255, 255, 0.1);
    border-radius: 3px;
  }
  &::-webkit-scrollbar-track {
    background: transparent;
  }
}

/* 诊断书各版块 */
.section-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
  margin-top: 10px;

  &:first-of-type {
    margin-top: 0;
  }

  h3 {
    margin: 0;
    font-size: 14px;
    font-weight: 700;
    color: #e2e8f0;
    letter-spacing: 0.5px;
  }

  .glow-indicator {
    width: 4px;
    height: 16px;
    border-radius: 2px;
    background: linear-gradient(180deg, #c084fc 0%, #6366f1 100%);
    box-shadow: 0 0 8px rgba(192, 132, 252, 0.8);

    &.purple {
      background: linear-gradient(180deg, #d8b4fe 0%, #a855f7 100%);
    }
    &.blue {
      background: linear-gradient(180deg, #38bdf8 0%, #0284c7 100%);
    }
  }
}

/* AI 诊断气泡 */
.narrative-bubble {
  background: rgba(30, 41, 59, 0.4);
  border: 1px solid rgba(255, 255, 255, 0.06);
  border-radius: 12px;
  padding: 16px;
  margin-bottom: 24px;
  line-height: 1.7;
  font-size: 13px;
  color: #cbd5e1;
  position: relative;
  box-shadow: inset 0 0 12px rgba(255, 255, 255, 0.02);

  .text-chunk {
    white-space: pre-wrap;
  }

  .ref-badge {
    margin: 0 3px;
    cursor: default;
    border-radius: 4px;
    font-weight: 600;
    font-family: monospace;
    transition: all 0.2s cubic-bezier(0.4, 0, 0.2, 1);

    &.is-linked {
      cursor: pointer;
      border: 1px solid rgba(255, 255, 255, 0.1);

      &:hover {
        transform: scale(1.08);
        box-shadow: 0 0 10px rgba(192, 132, 252, 0.4);
        border-color: rgba(192, 132, 252, 0.5);
      }
    }

    &.is-active {
      transform: scale(1.08);
      box-shadow: 0 0 12px rgba(192, 132, 252, 0.6);
      border-color: #c084fc !important;
      background-color: rgba(192, 132, 252, 0.25) !important;
    }
  }
}

/* 支撑证据卡片包装器 */
.evidence-card-wrapper {
  margin-bottom: 18px;
  transition: all 0.3s ease;

  :deep(.evidence-card) {
    margin-bottom: 0 !important; // 覆盖卡片自身的 margin
  }

  /* 呼吸高光动效 */
  :deep(.pulse-glow) {
    animation: glow-pulse-animation 1s ease-in-out;
  }
}

.drilldown-bar {
  margin-top: -1px;
  background: rgba(15, 23, 42, 0.4);
  border: 1px solid rgba(255, 255, 255, 0.06);
  border-top: none;
  border-bottom-left-radius: 12px;
  border-bottom-right-radius: 12px;
  padding: 8px 16px;
  display: flex;
  justify-content: flex-end;

  .drilldown-btn {
    border: 1px dashed rgba(192, 132, 252, 0.3) !important;
    background: transparent !important;
    color: #c084fc !important;
    font-size: 11px;
    padding: 4px 10px;
    border-radius: 6px;
    display: inline-flex;
    align-items: center;
    gap: 6px;
    height: 26px;

    &:hover {
      background: rgba(192, 132, 252, 0.1) !important;
      border-color: #c084fc !important;
      color: #d8b4fe !important;
    }
  }
}

/* 动画定义 */
@keyframes glow-pulse-animation {
  0% {
    box-shadow: 0 0 0 0 rgba(192, 132, 252, 0.4);
    border-color: rgba(192, 132, 252, 0.5);
  }
  50% {
    box-shadow: 0 0 25px 5px rgba(192, 132, 252, 0.7);
    border-color: rgba(192, 132, 252, 0.9);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(192, 132, 252, 0);
    border-color: rgba(255, 255, 255, 0.06);
  }
}

/* 时序归因流页面 */
.timeline-area {
  padding-right: 10px;
}

.sleek-timeline {
  margin-top: 15px;
  padding-left: 10px;

  :deep(.el-timeline-item__node) {
    background-color: #0f172a;
    border-width: 2px;
  }

  :deep(.el-timeline-item__timestamp) {
    color: #64748b;
    font-family: monospace;
    font-size: 11px;
  }
}

.timeline-node-card {
  background: rgba(30, 41, 59, 0.3);
  border: 1px solid rgba(255, 255, 255, 0.05);
  border-radius: 10px;
  padding: 12px;
  cursor: pointer;
  transition: all 0.3s cubic-bezier(0.4, 0, 0.2, 1);

  &:hover {
    background: rgba(30, 41, 59, 0.55);
    border-color: rgba(192, 132, 252, 0.3);
    transform: translateX(4px);
  }

  &.is-active {
    background: rgba(30, 41, 59, 0.7);
    border-color: rgba(192, 132, 252, 0.6);
    box-shadow: 0 0 15px rgba(192, 132, 252, 0.2);
    transform: translateX(4px);
  }

  .timeline-node-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 6px;

    .timeline-node-title {
      font-size: 12px;
      font-weight: 700;
      color: #f1f5f9;
    }

    .timeline-node-id {
      font-size: 10px;
      font-family: monospace;
      color: #64748b;
    }
  }

  .timeline-desc {
    margin: 0;
    font-size: 11px;
    color: #94a3b8;
    line-height: 1.4;
  }

  .timeline-footer {
    display: flex;
    justify-content: flex-end;
    margin-top: 6px;
    font-size: 10px;
    color: #64748b;
    font-family: monospace;
  }
}

/* Active Learning 反馈面板（卡 2.8）*/
.feedback-panel {
  background: rgba(10, 15, 30, 0.7);
  border-top: 1px solid rgba(255, 255, 255, 0.06);
  padding: 14px 20px 12px;

  .feedback-header {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-bottom: 10px;

    h3 {
      margin: 0;
      font-size: 13px;
      font-weight: 700;
      color: #e2e8f0;
      letter-spacing: 0.3px;
    }
    .glow-indicator.green {
      width: 4px;
      height: 14px;
      border-radius: 2px;
      background: linear-gradient(180deg, #34d399 0%, #059669 100%);
      box-shadow: 0 0 8px rgba(52, 211, 153, 0.7);
    }
  }

  .feedback-actions {
    display: flex;
    gap: 8px;
    margin-bottom: 10px;

    .verdict-btn {
      flex: 1;
      font-weight: 600;
      letter-spacing: 0.5px;
      height: 32px;
    }
  }

  .rationale-input :deep(.el-textarea__inner) {
    background: rgba(15, 23, 42, 0.5);
    border: 1px solid rgba(255, 255, 255, 0.08);
    color: #cbd5e1;
    font-size: 12px;
    resize: none;
  }

  .feedback-submit-row {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 10px;

    .hint-text {
      font-size: 11px;
      color: #64748b;
    }
  }
}

.feedback-submitted {
  background: rgba(16, 185, 129, 0.08);
  border-top: 1px solid rgba(16, 185, 129, 0.25);
  padding: 12px 20px;
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  color: #6ee7b7;

  .check-icon {
    font-size: 18px;
  }

  strong {
    color: #a7f3d0;
  }
}

/* 审计面板 */
.audit-footer {
  background: rgba(10, 15, 30, 0.8);
  border-top: 1px solid rgba(255, 255, 255, 0.05);
  padding: 12px 20px;
  font-size: 11px;
  color: #64748b;

  .audit-row {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 6px;

    &:last-child {
      margin-bottom: 0;
    }

    &.border-top {
      border-top: 1px dashed rgba(255, 255, 255, 0.04);
      padding-top: 6px;
      margin-top: 6px;
    }

    .label {
      color: #64748b;
    }

    .model-tag {
      background: rgba(255, 255, 255, 0.05) !important;
      border: 1px solid rgba(255, 255, 255, 0.1) !important;
      color: #94a3b8 !important;
      font-weight: 600;
      font-family: monospace;
    }

    .text-glow {
      color: #a78bfa;
      text-shadow: 0 0 6px rgba(167, 139, 250, 0.4);
    }

    .correlation-id {
      max-width: 480px;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
      font-family: monospace;
    }

    .copy-btn {
      color: #c084fc;
      padding: 0;
      height: auto;

      &:hover {
        color: #d8b4fe;
        text-shadow: 0 0 6px rgba(216, 180, 254, 0.4);
      }
    }
  }
}

.font-mono {
  font-family: monospace;
}
</style>
