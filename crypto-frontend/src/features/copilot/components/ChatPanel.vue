<template>
  <section class="copilot-conversation" aria-label="智能研判多轮对话">
    <div class="collaboration-container" :class="{ 'history-hidden': !historyVisible }">
      <!-- 左侧：历史会话栏 (Session List Panel) -->
      <ChatSessionList
        id="copilot-session-history"
        v-show="historyVisible"
        :sessions="sessions"
        :data-state="sessionsState"
        :active-session-id="activeSessionId"
        @create="handleCreateNewSession"
        @select="handleSelectSession"
        @delete="handleDeleteSession"
        @retry="loadSessions"
      />

      <!-- 右侧：活动对话视窗 (Active Chat Viewport) -->
      <div class="chat-viewport">
        <!-- 头部信息 -->
        <div class="chat-header">
          <div class="header-left">
            <button
              v-if="!docked"
              type="button"
              class="history-toggle"
              :aria-expanded="historyVisible"
              aria-controls="copilot-session-history"
              :aria-label="historyVisible ? '收起历史会话' : '展开历史会话'"
              @click="historyExpanded = !historyExpanded"
            >
              历史
            </button>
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
        <div v-if="sessionDetailsError" role="alert" class="chat-context-banner">
          历史消息加载失败，当前内容不能视为空会话。
          <el-button link @click="handleSelectSession(activeSessionId)">重新加载</el-button>
        </div>
        <ChatMessageList
          v-else
          ref="messagesContainer"
          :messages="messages"
          :loading="loading"
          :loading-stage="chatAbort ? loadingStage : '正在读取历史消息…'"
          :loading-elapsed="loadingElapsed"
          :symbol="currentSymbol"
          :quick-commands="quickCommands"
          @apply-command="applyQuickCommand"
          @feedback="handleAgentFeedback"
        />

        <ChatComposer
          v-model="inputMessage"
          :loading="loading"
          :can-stop="Boolean(chatAbort)"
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
import { createDataState, DATA_STATES } from '@/utils/dataState'
import { getUserProfile } from '@/api/auth'

const props = defineProps({
  docked: { type: Boolean, default: false },
  context: {
    type: Object,
    default: () => ({})
  }
})

const emit = defineEmits(['context-consumed', 'data-state-change', 'busy-change'])
const normalizedContext = computed(() => normalizeCopilotContext(props.context))
// 仅控制呈现，不重新读取、清空或卸载历史与当前对话。
const historyExpanded = ref(false)
const historyVisible = computed(() => !props.docked && historyExpanded.value)

// 核心状态
const loading = ref(false)
watch(loading, (value) => emit('busy-change', value), { immediate: true })
const sessions = ref([])
const sessionsLoading = ref(false)
const sessionsError = ref(false)
const sessionsState = computed(() =>
  createDataState({
    state: sessionsLoading.value
      ? DATA_STATES.LOADING
      : sessionsError.value
        ? DATA_STATES.ERROR
        : sessions.value.length
          ? DATA_STATES.SUCCESS
          : DATA_STATES.EMPTY,
    data: sessions.value,
    errorCode: sessionsError.value ? 'copilot_sessions_unavailable' : null,
    retryable: sessionsError.value
  })
)
watch(sessionsState, (state) => emit('data-state-change', state), { immediate: true })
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
// 长时调查工作流的中止控制器 + 输入草稿持久化
const chatAbort = ref(null)
// 历史请求可能乱序返回；只有当前选择代次可以更新页面。
let sessionSelectionRevision = 0
// 删除发出后禁止向同一会话发送，其他会话不受影响。
const deletingSessionIds = new Set()
const sessionDetailsError = ref(false)
// 缓存身份仅用于本机草稿命名空间，不作为服务端鉴权依据。
const currentDraftKey = () => {
  try {
    const userId = getUserProfile()?.userId
    return Number.isSafeInteger(userId) && userId > 0 ? `copilot:chat:draft:user:${userId}` : null
  } catch {
    return null
  }
}
const draftKey = currentDraftKey()

// 仅使用服务端事件更新阶段；计时器只显示等待时长，不推测后端进度。
const loadingElapsed = ref(0)
const loadingStage = ref('正在连接研判服务…')
let loadingTimer = null

watch(loading, (isLoading) => {
  if (loadingTimer) {
    clearInterval(loadingTimer)
    loadingTimer = null
  }
  if (isLoading) {
    loadingElapsed.value = 0
    loadingStage.value = '正在连接研判服务…'
    loadingTimer = setInterval(() => {
      loadingElapsed.value += 1
    }, 1000)
  }
})

onUnmounted(() => {
  sessionSelectionRevision += 1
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
  // 打开页面只准备草稿，不触发调查或规则编译；必须由用户明确发送。
  inputMessage.value = normalizedContext.value.initialMessage || readDraft()
  if (normalizedContext.value.initialMessage) {
    emit('context-consumed')
  }
  await loadSessions()
})

const readDraft = () => {
  try {
    if (!draftKey || currentDraftKey() !== draftKey) return ''
    return localStorage.getItem(draftKey) || ''
  } catch {
    return ''
  }
}

const writeDraft = (val) => {
  try {
    if (!draftKey || currentDraftKey() !== draftKey) return
    if (val) localStorage.setItem(draftKey, val)
    else localStorage.removeItem(draftKey)
  } catch {
    /* localStorage 不可用时静默降级 */
  }
}

// 加载历史会话
const loadSessions = async () => {
  sessionsLoading.value = true
  sessionsError.value = false
  try {
    // listChatSessions 已在 API 层解包，返回会话数组
    sessions.value = await listChatSessions()
  } catch (err) {
    sessionsError.value = true
    devError('获取历史会话失败:', err)
  } finally {
    sessionsLoading.value = false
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
  if (deletingSessionIds.has(sessionId)) {
    ElMessage.info('该会话正在删除，请等待操作完成。')
    return
  }
  if (chatAbort.value) {
    ElMessage.info('请先停止当前研判，再切换会话。')
    return
  }
  const revision = ++sessionSelectionRevision
  sessionDetailsError.value = false
  loading.value = true
  activeSessionId.value = sessionId
  messages.value = []
  const session = sessions.value.find((item) => item.sessionId === sessionId)
  currentSymbol.value = session?.symbol || normalizedContext.value.symbol
  try {
    // getChatSessionMessages 已在 API 层解包+归一化，返回前端 message 数组
    const list = await getChatSessionMessages(sessionId)
    if (revision !== sessionSelectionRevision) return
    messages.value = list.map(withAgentDecisionTrace)
    scrollToBottom()
  } catch (err) {
    if (revision !== sessionSelectionRevision) return
    sessionDetailsError.value = true
    devError('获取会话详情失败:', err)
    ElMessage.error('加载历史会话详情失败')
  } finally {
    if (revision === sessionSelectionRevision) loading.value = false
  }
}

// 新建会话
const handleCreateNewSession = () => {
  if (chatAbort.value) {
    ElMessage.info('请先停止当前研判，再开启新对话。')
    return
  }
  sessionSelectionRevision += 1
  sessionDetailsError.value = false
  loading.value = false
  activeSessionId.value = ''
  messages.value = []
  ElMessage.success('已开启新对话，请选择币种并输入指令。')
}

// 删除会话
const handleDeleteSession = async (sessionId) => {
  if (deletingSessionIds.has(sessionId)) return
  if (chatAbort.value && activeSessionId.value === sessionId) {
    ElMessage.info('请先停止当前研判，再删除会话。')
    return
  }
  try {
    await ElMessageBox.confirm('确定要删除这个会话以及所有聊天与推理记录吗？', '确认删除', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    if (chatAbort.value && activeSessionId.value === sessionId) {
      ElMessage.info('请先停止当前研判，再删除会话。')
      return
    }
    if (deletingSessionIds.has(sessionId)) return
    deletingSessionIds.add(sessionId)
    try {
      const result = await deleteChatSession(sessionId)
      if (result.deleted !== true) {
        ElMessage.warning('服务端未确认删除，会话内容已保留，请刷新历史列表后核对。')
        loadSessions()
        return
      }
    } finally {
      deletingSessionIds.delete(sessionId)
    }
    ElMessage.success('会话已成功删除')

    if (activeSessionId.value === sessionId) {
      sessionSelectionRevision += 1
      sessionDetailsError.value = false
      loading.value = false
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

const applyQuickCommand = (cmd) => {
  inputMessage.value = cmd
}

// 发送消息
const handleSendMessage = async () => {
  const content = inputMessage.value.trim()
  if (!content) return

  if (loading.value) return
  if (sessionDetailsError.value) {
    ElMessage.info('请先重新加载历史消息，或开启新对话。')
    return
  }
  if (deletingSessionIds.has(activeSessionId.value)) {
    ElMessage.info('当前会话正在删除，请等待操作完成或开启新对话。')
    return
  }

  loading.value = true
  showSuggestions.value = false
  inputMessage.value = ''
  writeDraft('') // 已发送，清空持久化草稿
  // 所有聊天分支（包括本地快捷命令）共用一个可取消请求，避免停止按钮只对流式分支生效。
  chatAbort.value = new AbortController()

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
      const compileRes = await compileCepRule(
        { symbol: currentSymbol.value, rule: rawRule },
        chatAbort.value.signal
      )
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

      const dryRunRes = await dryRunCepRule(
        { compiledRuleJson: compiledJson },
        chatAbort.value.signal
      )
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
            matchedTimes: Array.isArray(dryResult.matchedTimes) ? dryResult.matchedTimes : [],
            limitations
          }
        }),
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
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
      return
    } finally {
      loading.value = false
      chatAbort.value = null
    }
  }

  if (content.startsWith('/replay ')) {
    const txHash = content.substring(8).trim()
    try {
      const replayRes = await replaySandbox(
        {
          symbol: currentSymbol.value,
          targetTime: dayjs().format('YYYY-MM-DD HH:mm:ss'),
          excludeWhaleTxHash: txHash
        },
        chatAbort.value.signal
      )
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
      return
    } catch (err) {
      messages.value.push({
        messageId: 'cf-err-' + Date.now(),
        sender: 'agent',
        content: `**反事实 What-If 沙箱模拟失败**：\n\n> ${err.message || '找不到指定的鲸鱼转移流水或价格数据'}`,
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      return
    } finally {
      loading.value = false
      chatAbort.value = null
    }
  }

  // 3. 优先使用有认证 header 的 fetch-stream；共享 requestId 让未收到事件的 JSON 重试幂等。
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
          // 服务端已确认会话后立即保留入口，取消接收也能重新读取已保存的记录。
          activeSessionId.value = streamSessionId
        }
        if (eventType === 'accepted' || eventType === 'session')
          loadingStage.value = '请求已接收，等待服务端处理…'
        if (eventType === 'step') loadingStage.value = '服务端正在执行证据研判…'
        if (eventType === 'tool_status') {
          const status = envelope.payload?.status
          loadingStage.value = `工具 ${envelope.payload?.tool || '查询'}：${status === 'started' ? '执行中' : status === 'completed' ? '已返回' : '执行失败'}`
        }
        if (eventType === 'delta') loadingStage.value = '结论已生成，正在接收结果…'
        if (eventType === 'final') loadingStage.value = '正在确认结果保存…'
      }
    })
    const tracedReply = withAgentDecisionTrace(reply)
    messages.value.push(tracedReply)
    if (tracedReply.sessionId) {
      activeSessionId.value = tracedReply.sessionId
    }
    recordAgentChatKpi(tracedReply, Date.now() - chatStartMs)
    loadSessions()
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
        content:
          '已停止接收本次研判。服务端是否已停止或保存结果尚未确认，请重新打开会话核对后再决定是否重试。',
        createdAt: new Date().toISOString()
      })
      loadSessions()
      scrollToBottom()
    } else if (err?.streamFallbackAllowed === true) {
      try {
        const reply = await sendChatMessage(streamPayload, chatAbort.value.signal)
        const tracedReply = withAgentDecisionTrace(reply)
        messages.value.push(tracedReply)
        if (tracedReply.sessionId) activeSessionId.value = tracedReply.sessionId
        recordAgentChatKpi(tracedReply, Date.now() - chatStartMs)
        loadSessions()
        scrollToBottom()
      } catch (fallbackError) {
        devError('发送聊天失败:', fallbackError)
        messages.value.push({
          messageId: 'err-' + Date.now(),
          sender: 'agent',
          content: `**推理大脑执行故障**:\n\n> 智能决策模块在受限工具调用与证据校验链路中遇到底层超时或异常断流。\n\n请检查服务状态或稍后重试；本次请求未获得可确认的结论。`,
          createdAt: new Date().toISOString()
        })
        scrollToBottom()
      }
    } else {
      if (streamSessionId) activeSessionId.value = streamSessionId
      messages.value.push({
        messageId: 'stream-interrupted-' + Date.now(),
        sender: 'system',
        content: '推理流已中断。请重新打开会话检查服务端是否保存了结果，再决定是否重试。',
        createdAt: new Date().toISOString()
      })
      loadSessions()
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
      grounded: reply.grounded ?? null,
      evidenceCount: reply.evidenceCount ?? null,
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
      grounded: grounded ?? message.grounded ?? null,
      evidenceCount: evidenceCount ?? message.evidenceCount ?? null,
      dataMissingReason: dataMissingReason || message.dataMissingReason || null,
      isTemplateFallback: message.isTemplateFallback === true,
      fallbackReason: message.fallbackReason || null,
      decisionTraceId: message.decisionTraceId || buildAgentDecisionTraceId(message),
      decisionTriggerTimestamp: message.decisionTriggerTimestamp || resolveMessageTimestamp(message)
    }
  })
}

// 中止进行中的推理
const handleStopGeneration = () => {
  if (chatAbort.value) chatAbort.value.abort()
}

// 监听用户输入以触发斜杠提示
const handleInput = (val) => {
  writeDraft(val) // 实时持久化草稿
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
