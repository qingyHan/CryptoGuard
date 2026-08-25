<template>
  <section class="copilot-conversation" aria-label="智能协同多轮推理对话">
    <div class="collaboration-container">
      <!-- 左侧：历史会话栏 (Session List Panel) -->
      <ChatSessionList
        :sessions="sessions"
        :active-session-id="activeSessionId"
        @create="handleCreateNewSession"
        @select="handleSelectSession"
        @delete="handleDeleteSession"
      />

      <!-- 右侧：活动对话视窗 (Active Chat Viewport) -->
      <div class="chat-viewport">
        <!-- 头部信息 -->
        <div class="chat-header">
          <div class="header-left">
            <span class="status-indicator online"></span>
            <span class="header-title">推理决策大脑</span>
            <el-select
              v-model="currentSymbol"
              aria-label="研判交易对"
              placeholder="选择交易对"
              size="small"
              class="symbol-selector"
              :disabled="messages.length > 0"
            >
              <el-option v-for="sym in symbolOptions" :key="sym" :label="sym" :value="sym" />
            </el-select>
          </div>
          <button
            v-if="activeSessionId"
            type="button"
            class="header-right trace-button font-mono"
            :title="`复制完整 Trace ID：${activeSessionId}`"
            aria-label="复制完整 Trace ID"
            @click="copyTraceId"
          >
            Trace {{ abbreviatedTraceId }}
            <span class="trace-copy-hint">复制</span>
          </button>
        </div>

        <div v-if="normalizedContext.label" class="chat-context-banner">
          <span class="chat-context-eyebrow">CONTEXT</span>
          <span class="chat-context-label" :title="normalizedContext.label">
            {{ normalizedContext.label }}
          </span>
          <span v-if="normalizedContext.alertId" class="chat-context-alert"
            >告警 {{ normalizedContext.alertId }}</span
          >
        </div>

        <!-- 聊天区域 -->
        <ChatMessageList
          ref="messagesContainer"
          :messages="messages"
          :loading="loading"
          :loading-stage="loadingStage"
          :loading-elapsed="loadingElapsed"
          :symbol="currentSymbol"
          :quick-commands="quickCommands"
          @apply-command="applyQuickCommand"
          @feedback="handleAgentFeedback"
        />

        <ChatComposer
          v-model="inputMessage"
          :loading="loading"
          :show-suggestions="showSuggestions"
          :suggestions="suggestions"
          @input="handleInput"
          @send="handleSendMessage"
          @stop="handleStopGeneration"
          @select-suggestion="selectSuggestion"
        />
      </div>
    </div>
  </section>
</template>

<script setup>
import { ref, watch, computed, onMounted, onUnmounted } from 'vue'
import {
  sendChatMessage,
  streamChatMessage,
  listChatSessions,
  getChatSessionMessages,
  deleteChatSession,
  trackKpiEvent,
  compileCepRule,
  dryRunCepRule,
  replaySandbox
} from '@/api/cognition'
import ChatSessionList from './ChatSessionList.vue'
import ChatComposer from './ChatComposer.vue'
import ChatMessageList from './ChatMessageList.vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import { devError } from '@/utils/devLog'
import { normalizeCopilotContext } from '../copilotContext'

const props = defineProps({
  context: {
    type: Object,
    default: () => ({})
  }
})

const emit = defineEmits(['context-consumed'])
const normalizedContext = computed(() => normalizeCopilotContext(props.context))

// 核心状态
const loading = ref(false)
const sessions = ref([])
const activeSessionId = ref('')
const currentSymbol = ref('BTC-USDT')
const messages = ref([])
const inputMessage = ref('')
const messagesContainer = ref(null)
const abbreviatedTraceId = computed(() => {
  if (!activeSessionId.value) return ''
  if (activeSessionId.value.length <= 16) return activeSessionId.value
  return `${activeSessionId.value.slice(0, 8)}…${activeSessionId.value.slice(-4)}`
})

const copyTraceId = () => {
  if (!activeSessionId.value) return
  const clipboard = navigator.clipboard
  if (!clipboard?.writeText) {
    ElMessage.error('当前浏览器不支持自动复制，请手动选择 Trace ID')
    return
  }
  clipboard
    .writeText(activeSessionId.value)
    .then(() => ElMessage.success('Trace ID 已复制'))
    .catch(() => ElMessage.error('复制失败，请手动选择 Trace ID'))
}
// F8：长时 ReAct 推理的中止控制器 + 输入草稿持久化
const chatAbort = ref(null)
const DRAFT_KEY = 'copilot:chat:draft'

// F5（轻量版）：推理进行中的阶段提示 + 已耗时计时，消除"只有 spinner 像卡死"的观感。
// 后端为一次性返回（非真流式），此处用通用阶段文案 + 真实计时，不虚构"当前正在调用某工具"。
const LOADING_STAGES = [
  '正在理解你的问题…',
  '正在检索项目内行情 / 告警 / 链上证据…',
  '正在多步推理与交叉验证…',
  '正在综合生成结论…'
]
const loadingElapsed = ref(0)
const loadingStageIndex = ref(0)
const loadingStage = computed(() => LOADING_STAGES[loadingStageIndex.value])
let loadingTimer = null

watch(loading, (isLoading) => {
  if (loadingTimer) {
    clearInterval(loadingTimer)
    loadingTimer = null
  }
  if (isLoading) {
    loadingElapsed.value = 0
    loadingStageIndex.value = 0
    loadingTimer = setInterval(() => {
      loadingElapsed.value += 1
      // 每约 3s 推进一个阶段，封顶在最后一个，避免误导性"完成"
      const next = Math.floor(loadingElapsed.value / 3)
      loadingStageIndex.value = Math.min(next, LOADING_STAGES.length - 1)
    }, 1000)
  }
})

onUnmounted(() => {
  if (loadingTimer) clearInterval(loadingTimer)
  if (chatAbort.value) chatAbort.value.abort()
})

// 斜杠建议状态
const showSuggestions = ref(false)
const suggestions = [
  {
    cmd: '/rule ',
    desc: '[自然语言CEP编译] 输入自然语言，编译为 Flink CEP 规则（24h 滑动窗口安全阻断）',
    example: '/rule 当 ETH 发生大额鲸鱼转移时告警'
  },
  {
    cmd: '/replay ',
    desc: '[What-If反事实回放] 格式: /replay [巨鲸大额哈希]，分析剔除大单冲击影响',
    example: '/replay 0xbc3a67d6db6c382f'
  }
]

const quickCommands = [
  {
    label: '深度行情诊断',
    command: '帮我深度诊断一下当前的K线走势和量化预测数据',
    icon: 'Aim'
  },
  {
    label: '自然语言规则编译',
    command: '/rule 当 ETH 发生大于 500 万美元的巨鲸大单且成交量暴涨 3 倍时通知我',
    icon: 'Cpu'
  },
  {
    label: '反事实回放',
    command: '/replay 0xbc3a67d6db6c382f',
    icon: 'Histogram'
  }
]

// 候选交易对：预置 4 个常用对 + 当前归一化交易对（容纳来自告警的任意 symbol）
const PRESET_SYMBOLS = ['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT']
const symbolOptions = computed(() => {
  const set = new Set(PRESET_SYMBOLS)
  if (currentSymbol.value) set.add(currentSymbol.value)
  return Array.from(set)
})

onMounted(async () => {
  currentSymbol.value = normalizedContext.value.symbol
  if (!normalizedContext.value.initialMessage) {
    inputMessage.value = readDraft()
  }
  await loadSessions()
  if (normalizedContext.value.initialMessage) {
    await handlePreseedMessage(normalizedContext.value.initialMessage)
  }
})

const readDraft = () => {
  try {
    return localStorage.getItem(DRAFT_KEY) || ''
  } catch {
    return ''
  }
}

const writeDraft = (val) => {
  try {
    if (val) localStorage.setItem(DRAFT_KEY, val)
    else localStorage.removeItem(DRAFT_KEY)
  } catch {
    /* localStorage 不可用时静默降级 */
  }
}

// 加载历史会话
const loadSessions = async () => {
  try {
    // listChatSessions 已在 API 层解包，返回会话数组
    sessions.value = await listChatSessions()
  } catch (err) {
    devError('获取历史会话失败:', err)
  }
}

const normalizeTracePart = (value, fallback) => {
  const text = String(value || fallback || '').trim()
  return text.replace(/[^A-Za-z0-9_.-]/g, '_') || fallback
}

const resolveMessageTimestamp = (message) => {
  const parsed = Date.parse(message?.createdAt || '')
  return Number.isFinite(parsed) ? parsed : Date.now()
}

const buildAgentDecisionTraceId = (message) => {
  const sessionId = normalizeTracePart(
    message?.sessionId || activeSessionId.value,
    'session-unknown'
  )
  const messageId = normalizeTracePart(
    message?.messageId,
    `message-${resolveMessageTimestamp(message)}`
  )
  return `agent:${sessionId}:${messageId}`
}

const withAgentDecisionTrace = (message) => {
  if (!message || message.sender !== 'agent') {
    return message
  }
  const decisionTriggerTimestamp =
    message.decisionTriggerTimestamp || resolveMessageTimestamp(message)
  return {
    ...message,
    decisionTraceId: message.decisionTraceId || buildAgentDecisionTraceId(message),
    decisionTriggerTimestamp
  }
}

const createChatRequestId = () => {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID()
  return `chat-${Date.now()}-${Math.random().toString(36).slice(2, 12)}`
}

// 选择会话
const handleSelectSession = async (sessionId) => {
  loading.value = true
  activeSessionId.value = sessionId
  try {
    // getChatSessionMessages 已在 API 层解包+归一化，返回前端 message 数组
    const list = await getChatSessionMessages(sessionId)
    messages.value = list.map(withAgentDecisionTrace)
    if (list.length > 0) {
      const sess = sessions.value.find((s) => s.sessionId === sessionId)
      if (sess) {
        currentSymbol.value = sess.symbol || 'BTC-USDT'
      }
    }
    scrollToBottom()
  } catch (err) {
    devError('获取会话详情失败:', err)
    ElMessage.error('加载历史会话详情失败')
  } finally {
    loading.value = false
  }
}

// 新建会话
const handleCreateNewSession = () => {
  activeSessionId.value = ''
  messages.value = []
  ElMessage.success('已开启新对话，请选择币种并输入指令。')
}

// 删除会话
const handleDeleteSession = async (sessionId) => {
  try {
    await ElMessageBox.confirm('确定要删除这个会话以及所有聊天与推理记录吗？', '确认删除', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    await deleteChatSession(sessionId)
    ElMessage.success('会话已成功删除')

    if (activeSessionId.value === sessionId) {
      activeSessionId.value = ''
      messages.value = []
    }
    loadSessions()
  } catch (err) {
    if (err !== 'cancel') {
      devError('删除会话失败:', err)
      ElMessage.error('删除会话失败')
    }
  }
}

// 预热/代入初始消息
const handlePreseedMessage = async (msg) => {
  inputMessage.value = msg
  emit('context-consumed')
  await handleSendMessage()
}

const applyQuickCommand = (cmd) => {
  inputMessage.value = cmd
}

// 发送消息
const handleSendMessage = async () => {
  const content = inputMessage.value.trim()
  if (!content) return

  if (loading.value) return

  loading.value = true
  showSuggestions.value = false
  inputMessage.value = ''
  writeDraft('') // 已发送，清空持久化草稿
  const wasNewSession = !activeSessionId.value // F9：仅新会话才需全量刷新列表

  // 1. 本地立即压入 User 消息
  const tempUserMsg = {
    messageId: 'temp-user-' + Date.now(),
    sessionId: activeSessionId.value || '',
    sender: 'user',
    content: content,
    createdAt: new Date().toISOString()
  }
  messages.value.push(tempUserMsg)
  scrollToBottom()

  // 2. 拦截特殊斜杠前端快捷处理以增强人机交互
  if (content.startsWith('/rule ')) {
    const rawRule = content.substring(6).trim()
    try {
      // API 1: 编译规则
      const compileRes = await compileCepRule({ symbol: currentSymbol.value, rule: rawRule })
      const compiledJson = compileRes.data || compileRes

      // 压入系统级/智能体中间回复
      messages.value.push({
        messageId: 'cep-compile-' + Date.now(),
        sender: 'agent',
        content: `### 自然语言 CEP 规则编译结果\n\n您输入的指令已成功翻译为 CEP JSON 中间体（**已通过 24 小时最大滑动窗口安全阻断门**）。\n\n系统将使用最多 30 天的可观测 K 线执行受限近似评估：`,
        viewSpec: JSON.stringify({
          type: 'GENERIC',
          title: 'Flink CEP JSON 规格书',
          data: compiledJson
        }),
        createdAt: new Date().toISOString()
      })
      scrollToBottom()

      // 编译成功后自动串联最多 30 天的受限近似评估，不宣称部署或 Flink 等价执行。
      messages.value.push({
        messageId: 'cep-dryrun-loading-' + Date.now(),
        sender: 'system',
        content: `正在读取 ClickHouse 可观测 K 线，并执行受限的 1–2 步确定性 CEP 近似评估...`,
        createdAt: new Date().toISOString()
      })
      scrollToBottom()

      const dryRunRes = await dryRunCepRule({ compiledRuleJson: compiledJson })
      const dryResult = dryRunRes.data || dryRunRes
      const limitations = Array.isArray(dryResult.limitations) ? dryResult.limitations : []
      const limitationText =
        limitations.length > 0
          ? limitations.map((item) => `- ${item}`).join('\n')
          : '- 未返回限制说明'

      // 移除加载中通知
      messages.value = messages.value.filter((m) => !m.messageId.startsWith('cep-dryrun-loading-'))

      // 压入 Dry-run 诊断书
      messages.value.push({
        messageId: 'cep-dryrun-result-' + Date.now(),
        sender: 'agent',
        content: `### CEP 受限近似评估报告\n\n- **状态**: ${dryResult.status || 'UNKNOWN'}\n- **评估引擎**: ${dryResult.engine || 'UNKNOWN'}\n- **样本 K 线**: ${dryResult.sampleBars ?? 0} 条\n- **实际观测跨度**: ${dryResult.observedDays ?? 0} 天\n- **匹配总数**: **${dryResult.totalTriggers ?? 0}**\n- **日均匹配频次**: ${dryResult.triggerFrequencyPerDay ?? 0}\n- **诊断**: ${dryResult.diagnostics || '未返回诊断'}\n\n**限制**\n${limitationText}\n\n该结果不等价于 Flink 生产执行，也不表示规则已部署。下方仅展示观测窗口内的匹配时刻：`,
        // 真实呈现 dry-run 返回的触发时间戳；不再伪造 price/qty/maker 全 0 喂给成交脉冲图
        viewSpec: JSON.stringify({
          type: 'GENERIC',
          title: '触发时刻明细',
          data: {
            status: dryResult.status || 'UNKNOWN',
            engine: dryResult.engine || 'UNKNOWN',
            totalTriggers: dryResult.totalTriggers ?? 0,
            triggerFrequencyPerDay: dryResult.triggerFrequencyPerDay ?? 0,
            sampleBars: dryResult.sampleBars ?? 0,
            observedDays: dryResult.observedDays ?? 0,
            matchedTimes: dryResult.matchedTimes || [],
            limitations
          }
        }),
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      loading.value = false
      return
    } catch (err) {
      messages.value = messages.value.filter((m) => !m.messageId.startsWith('cep-dryrun-loading-'))
      messages.value.push({
        messageId: 'cep-err-' + Date.now(),
        sender: 'agent',
        content: `**CEP 编译或近似评估失败**：\n\n> ${err.message || err.data || '规则超出支持范围或评估数据不可用。'}\n\n请检查规则条件、步数和滑动窗口后重试。`,
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      loading.value = false
      return
    }
  }

  if (content.startsWith('/replay ')) {
    const txHash = content.substring(8).trim()
    try {
      const replayRes = await replaySandbox({
        symbol: currentSymbol.value,
        targetTime: dayjs().format('YYYY-MM-DD HH:mm:ss'),
        excludeWhaleTxHash: txHash
      })
      const resultObj = replayRes.data || replayRes

      messages.value.push({
        messageId: 'cf-replay-' + Date.now(),
        sender: 'agent',
        content: resultObj.narrative || '反事实回放模拟已完成！',
        viewSpec: JSON.stringify({
          type: 'COUNTERFACTUAL_DOUBLE_TRACK',
          title: `反事实双轨模型: ${currentSymbol.value}`,
          data: resultObj
        }),
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      loading.value = false
      return
    } catch (err) {
      messages.value.push({
        messageId: 'cf-err-' + Date.now(),
        sender: 'agent',
        content: `**反事实 What-If 沙箱模拟失败**：\n\n> ${err.message || '找不到指定的鲸鱼转移流水或价格数据'}`,
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      loading.value = false
      return
    }
  }

  // 3. 优先使用有认证 header 的 fetch-stream；共享 requestId 让未收到事件的 JSON 重试幂等。
  chatAbort.value = new AbortController()
  const chatStartMs = Date.now()
  let lastSequence = 0
  const requestedSessionId = activeSessionId.value || `session-${createChatRequestId()}`
  let streamSessionId = requestedSessionId
  const streamPayload = {
    sessionId: requestedSessionId,
    symbol: currentSymbol.value,
    message: content,
    requestId: createChatRequestId()
  }
  try {
    const reply = await streamChatMessage(streamPayload, {
      signal: chatAbort.value.signal,
      onEvent: (eventType, envelope) => {
        const sequence = Number(envelope?.sequence || 0)
        if (!Number.isInteger(sequence) || sequence <= lastSequence) return
        lastSequence = sequence
        if (eventType === 'session') {
          streamSessionId = envelope?.payload?.sessionId || streamSessionId
        }
        if (eventType === 'step') {
          loadingStageIndex.value = Math.min(2, LOADING_STAGES.length - 1)
        }
      }
    })
    const tracedReply = withAgentDecisionTrace(reply)
    messages.value.push(tracedReply)
    if (tracedReply.sessionId) {
      activeSessionId.value = tracedReply.sessionId
    }
    recordAgentChatKpi(tracedReply, Date.now() - chatStartMs)
    if (wasNewSession) loadSessions()
    scrollToBottom()
  } catch (err) {
    if (
      err?.code === 'ERR_CANCELED' ||
      err?.name === 'CanceledError' ||
      err?.name === 'AbortError'
    ) {
      messages.value.push({
        messageId: 'aborted-' + Date.now(),
        sender: 'system',
        content: '⏹️ 已中止本次推理。',
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
    } else if (err?.streamFallbackAllowed === true) {
      try {
        const reply = await sendChatMessage(streamPayload, chatAbort.value.signal)
        const tracedReply = withAgentDecisionTrace(reply)
        messages.value.push(tracedReply)
        if (tracedReply.sessionId) activeSessionId.value = tracedReply.sessionId
        recordAgentChatKpi(tracedReply, Date.now() - chatStartMs)
        if (wasNewSession) loadSessions()
        scrollToBottom()
      } catch (fallbackError) {
        devError('发送聊天失败:', fallbackError)
        messages.value.push({
          messageId: 'err-' + Date.now(),
          sender: 'agent',
          content: `**推理大脑执行故障**:\n\n> 智能决策模块在 Thought-Action-Observation 闭环计算中由于底层超时或异常断流。\n\n我们将平滑降级，提示您检查 ClickHouse 数据库或大模型 API Key。`,
          createdAt: new Date().toISOString()
        })
        scrollToBottom()
      }
    } else {
      if (streamSessionId) activeSessionId.value = streamSessionId
      messages.value.push({
        messageId: 'stream-interrupted-' + Date.now(),
        sender: 'system',
        content: '推理流已中断。本次会话已保存，可重新打开会话查看已完成内容或重新提交问题。',
        createdAt: new Date().toISOString()
      })
      if (wasNewSession) loadSessions()
      scrollToBottom()
    }
  } finally {
    loading.value = false
    chatAbort.value = null
  }
}

const recordAgentChatKpi = (reply, latencyMs) => {
  trackKpiEvent({
    eventType: 'agent_chat_response',
    alertId: normalizedContext.value.alertId || null,
    symbol: currentSymbol.value,
    latencyMs,
    extra: {
      source: 'agent-chat',
      sessionId: reply.sessionId || activeSessionId.value || null,
      messageId: reply.messageId || null,
      grounded: reply.grounded === true,
      evidenceCount: Number(reply.evidenceCount || 0),
      dataMissingReason: reply.dataMissingReason || null,
      isTemplateFallback: reply.isTemplateFallback === true,
      fallbackReason: reply.fallbackReason || null,
      stepCount: Array.isArray(reply.steps) ? reply.steps.length : 0,
      decisionTraceId: reply.decisionTraceId || buildAgentDecisionTraceId(reply),
      decisionTriggerTimestamp: reply.decisionTriggerTimestamp || resolveMessageTimestamp(reply)
    }
  })
}

const handleAgentFeedback = ({ message, feedback, grounded, evidenceCount, dataMissingReason }) => {
  if (!message || message.sender !== 'agent') return
  if (!['HELPFUL', 'MISLEADING', 'ADOPTED', 'IGNORED'].includes(feedback)) return

  trackKpiEvent({
    eventType: 'agent_chat_feedback',
    alertId: normalizedContext.value.alertId || null,
    symbol: currentSymbol.value,
    latencyMs: null,
    extra: {
      source: 'agent-chat',
      sessionId: message.sessionId || activeSessionId.value || null,
      messageId: message.messageId || null,
      feedback,
      grounded: grounded ?? message.grounded === true,
      evidenceCount: Number(evidenceCount ?? message.evidenceCount ?? 0),
      dataMissingReason: dataMissingReason || message.dataMissingReason || null,
      isTemplateFallback: message.isTemplateFallback === true,
      fallbackReason: message.fallbackReason || null,
      decisionTraceId: message.decisionTraceId || buildAgentDecisionTraceId(message),
      decisionTriggerTimestamp: message.decisionTriggerTimestamp || resolveMessageTimestamp(message)
    }
  })
}

// F8：中止进行中的推理
const handleStopGeneration = () => {
  if (chatAbort.value) chatAbort.value.abort()
}

// 监听用户输入以触发斜杠提示
const handleInput = (val) => {
  writeDraft(val) // F8：实时持久化草稿
  if (val.trim() === '/') {
    showSuggestions.value = true
  } else if (!val.includes('/')) {
    showSuggestions.value = false
  }
}

const selectSuggestion = (sug) => {
  inputMessage.value = sug.cmd
  showSuggestions.value = false
}

const scrollToBottom = () => {
  messagesContainer.value?.scrollToBottom?.()
}
</script>

<style scoped lang="scss" src="./ChatPanel.scss"></style>
