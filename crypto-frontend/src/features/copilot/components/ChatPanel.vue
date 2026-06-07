<template>
  <el-drawer
    v-model="visible"
    title="智能协同 · 多轮推理对话"
    size="960px"
    destroy-on-close
    :before-close="handleClose"
    class="collaboration-drawer"
  >
    <div class="collaboration-container">
      <!-- 左侧：历史会话栏 (Session List Panel) -->
      <div class="session-sidebar">
        <div class="sidebar-header">
          <el-button type="primary" :icon="Plus" class="new-session-btn" @click="handleCreateNewSession">
            开启新对话
          </el-button>
        </div>
        
        <el-scrollbar class="session-list-scroll">
          <div class="session-list">
            <div
              v-for="sess in sessions"
              :key="sess.sessionId"
              class="session-item"
              :class="{ 'is-active': activeSessionId === sess.sessionId }"
              @click="handleSelectSession(sess.sessionId)"
            >
              <div class="session-item-body">
                <div class="session-item-title">
                  <el-icon class="icon"><ChatLineRound /></el-icon>
                  <span class="session-title-text">{{ sess.title || sess.symbol || 'BTC-USDT' }}</span>
                </div>
                <div class="session-item-meta">
                  <span class="symbol-badge font-mono">{{ sess.symbol || 'BTC-USDT' }}</span>
                  <span v-if="sess.messageCount" class="msg-count">{{ sess.messageCount }} 条</span>
                  <span class="session-item-time">{{ formatDateTime(sess.updatedAt || sess.createdAt) }}</span>
                </div>
              </div>
              <el-button
                type="text"
                :icon="Delete"
                class="delete-session-btn"
                @click.stop="handleDeleteSession(sess.sessionId)"
              />
            </div>
            <div v-if="sessions.length === 0" class="empty-sessions">
              暂无历史会话
            </div>
          </div>
        </el-scrollbar>
      </div>

      <!-- 右侧：活动对话视窗 (Active Chat Viewport) -->
      <div class="chat-viewport">
        <!-- 头部信息 -->
        <div class="chat-header">
          <div class="header-left">
            <span class="status-indicator online"></span>
            <span class="header-title">推理决策大脑</span>
            <el-select
              v-model="currentSymbol"
              placeholder="选择交易对"
              size="small"
              class="symbol-selector"
              :disabled="messages.length > 0"
            >
              <el-option
                v-for="sym in symbolOptions"
                :key="sym"
                :label="sym"
                :value="sym"
              />
            </el-select>
          </div>
          <div class="header-right font-mono" v-if="activeSessionId">
            Trace ID: {{ activeSessionId.substring(0, 8) }}...
          </div>
        </div>

        <!-- 聊天区域 -->
        <div class="chat-messages-area" ref="messagesContainer">
          <!-- 会话前置欢迎卡片 -->
          <div v-if="messages.length === 0" class="welcome-box">
            <div class="welcome-icon">
              <el-icon><Cpu /></el-icon>
            </div>
            <h3>加密资产智能协同大脑</h3>
            <p>基于「思考-行动-观察」(ReAct) 推理框架，调用项目内行情 / 告警 / 套利 / 链上数据进行多轮分析与追因。</p>
            <div class="quick-commands">
              <div class="command-card" @click="applyQuickCommand('帮我深度诊断一下当前的K线走势和量化预测数据')">
                <el-icon><Aim /></el-icon>
                <span>深度行情诊断</span>
              </div>
              <div class="command-card" @click="applyQuickCommand('/rule 当 ETH 发生大于 500 万美元的巨鲸大单且成交量暴涨 3 倍时通知我')">
                <el-icon><Cpu /></el-icon>
                <span>自然语言规则编译</span>
              </div>
              <div class="command-card" @click="applyQuickCommand('/replay 0xbc3a67d6db6c382f')">
                <el-icon><Histogram /></el-icon>
                <span>反事实回放</span>
              </div>
            </div>
          </div>

          <!-- 消息气泡渲染 -->
          <div
            v-for="msg in messages"
            :key="msg.messageId"
            class="message-wrapper"
            :class="msg.sender === 'user' ? 'is-user' : 'is-agent'"
          >
            <!-- 头像/图标 -->
            <div class="message-avatar">
              <el-icon v-if="msg.sender === 'user'"><User /></el-icon>
              <el-icon v-else><Cpu /></el-icon>
            </div>

            <div class="message-bubble-wrapper">
              <!-- ReAct 推理步骤小手风琴 (只有 Agent 的消息在顶部渲染) -->
              <div v-if="msg.steps && msg.steps.length > 0" class="react-accordion-container">
                <div class="agent-evidence-strip">
                  <span class="evidence-pill">{{ msg.steps.length }} steps</span>
                  <span class="evidence-pill">{{ countToolSteps(msg.steps) }} tools</span>
                  <span v-if="msg.isTemplateFallback" class="evidence-pill fallback">
                    fallback: {{ msg.fallbackReason || 'template' }}
                  </span>
                </div>
                <el-collapse class="react-collapse">
                  <el-collapse-item name="react-steps">
                    <template #title>
                      <div class="collapse-header">
                        <span class="gear-icon spinning">⚙️</span>
                        <span>展开智能体 ReAct 推理逻辑链 (共 {{ msg.steps.length }} 步)</span>
                      </div>
                    </template>
                    <div class="step-timeline">
                      <div v-for="step in msg.steps" :key="step.stepNumber" class="step-card">
                        <div class="step-card-header font-bold text-glow">
                          第 {{ step.stepNumber }} 步推理 (耗时: {{ step.durationMs }}ms)
                        </div>
                        <div class="step-field">
                          <span class="label">🧠 思考 (Thought):</span>
                          <p class="content-text thought-text">{{ step.thought }}</p>
                        </div>
                        <div class="step-field" v-if="step.action">
                          <span class="label">🛠️ 调用工具 (Action):</span>
                          <code class="code-box">{{ step.action }}({{ step.actionInput }})</code>
                        </div>
                        <div class="step-field" v-if="step.observation">
                          <span class="label">🔍 观测结果 (Observation):</span>
                          <el-scrollbar max-height="120px" class="observation-scroll">
                            <pre class="observation-pre font-mono"><code>{{ formatJsonString(step.observation) }}</code></pre>
                          </el-scrollbar>
                        </div>
                      </div>
                    </div>
                  </el-collapse-item>
                </el-collapse>
              </div>

              <!-- 消息主体 -->
              <div class="message-bubble">
                <!-- Markdown/Text 段落 -->
                <div class="message-content" v-html="renderMarkdown(msg.content)"></div>
                
                <!-- 动态 DSL 渲染看板 -->
                <div v-if="msg.viewSpec && hasValidViewSpec(msg.viewSpec)" class="inline-view-renderer">
                  <DynamicViewRenderer
                    :type="getViewSpecType(msg.viewSpec)"
                    :title="getViewSpecTitle(msg.viewSpec)"
                    :symbol="currentSymbol"
                    :data="getViewSpecData(msg.viewSpec)"
                  />
                </div>
              </div>

              <div class="message-time font-mono">
                {{ formatTimeOnly(msg.createdAt) }}
              </div>
            </div>
          </div>

          <!-- 输入中/加载中打字状态 -->
          <div v-if="loading" class="message-wrapper is-agent">
            <div class="message-avatar">
              <el-icon class="spinning"><Cpu /></el-icon>
            </div>
            <div class="message-bubble-wrapper">
              <div class="message-bubble loading-bubble">
                <span class="pulse-text">{{ loadingStage }}</span>
                <div class="dot-flashing"></div>
                <span class="elapsed-badge font-mono">{{ loadingElapsed }}s</span>
              </div>
            </div>
          </div>
        </div>

        <!-- 底部输入区 -->
        <div class="chat-input-area">
          <!-- 快捷斜杠建议建议建议 -->
          <div class="slash-suggestions" v-if="showSuggestions">
            <div class="suggestion-header">
              <el-icon><Cpu /></el-icon> 快捷风控协作指令集
            </div>
            <div
              v-for="sug in suggestions"
              :key="sug.cmd"
              class="suggestion-item"
              @click="selectSuggestion(sug)"
            >
              <span class="cmd-text font-mono font-bold">{{ sug.cmd }}</span>
              <span class="cmd-desc">{{ sug.desc }}</span>
            </div>
          </div>

          <div class="input-form">
            <el-input
              v-model="inputMessage"
              type="textarea"
              :rows="3"
              placeholder="输入消息，键入 '/' 触发快捷风控编译与反事实实验指令..."
              @keydown.enter.exact.prevent="handleSendMessage"
              @input="handleInput"
              class="chat-input-field"
            />
            <div class="input-actions">
              <span class="tips font-mono">Enter 发送 · Shift+Enter 换行</span>
              <el-button
                v-if="loading"
                type="danger"
                plain
                @click="handleStopGeneration"
                class="send-btn"
              >
                ⏹️ 中止
              </el-button>
              <el-button
                v-else
                type="primary"
                @click="handleSendMessage"
                class="send-btn"
              >
                发送指令
              </el-button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<script setup>
import { ref, watch, nextTick, computed, onUnmounted } from 'vue'
import {
  sendChatMessage,
  listChatSessions,
  getChatSessionMessages,
  deleteChatSession,
  compileCepRule,
  dryRunCepRule,
  replaySandbox
} from '@/api/cognition'
import DynamicViewRenderer from './DynamicViewRenderer.vue'
import { Plus, Delete, ChatLineRound, Cpu, Aim, Histogram, User } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import { renderMarkdown } from '@/utils/markdown'
import { normalizeSymbol } from '@/utils/formatters'

const props = defineProps({
  modelValue: {
    type: Boolean,
    required: true
  },
  preseededSymbol: {
    type: String,
    default: 'BTC-USDT'
  },
  preseededMessage: {
    type: String,
    default: ''
  }
})

const emit = defineEmits(['update:modelValue'])

const visible = computed({
  get: () => props.modelValue,
  set: (val) => emit('update:modelValue', val)
})

// 核心状态
const loading = ref(false)
const sessions = ref([])
const activeSessionId = ref('')
const currentSymbol = ref('BTC-USDT')
const messages = ref([])
const inputMessage = ref('')
const messagesContainer = ref(null)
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
})

// 斜杠建议状态
const showSuggestions = ref(false)
const suggestions = [
  { cmd: '/rule ', desc: '[自然语言CEP编译] 输入自然语言，编译为 Flink CEP 规则（24h 滑动窗口安全阻断）', example: '/rule 当 ETH 发生大额鲸鱼转移时告警' },
  { cmd: '/replay ', desc: '[What-If反事实回放] 格式: /replay [巨鲸大额哈希]，分析剔除大单冲击影响', example: '/replay 0xbc3a67d6db6c382f' }
]

// 候选交易对：预置 4 个常用对 + 当前归一化交易对（容纳来自告警的任意 symbol）
const PRESET_SYMBOLS = ['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT']
const symbolOptions = computed(() => {
  const set = new Set(PRESET_SYMBOLS)
  if (currentSymbol.value) set.add(currentSymbol.value)
  return Array.from(set)
})

// 监听打开状态
watch(visible, (isOpen) => {
  if (isOpen) {
    // 入口归一化：告警侧传入的 BTCUSDT(无连字符) → BTC-USDT，对齐选择器与后端工具契约
    currentSymbol.value = normalizeSymbol(props.preseededSymbol) || 'BTC-USDT'
    // F8：恢复未发送草稿（preseed 优先级更高）
    if (!props.preseededMessage) {
      inputMessage.value = readDraft()
    }
    loadSessions().then(() => {
      if (props.preseededMessage) {
        handlePreseedMessage(props.preseededMessage)
      }
    })
  } else {
    resetState()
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

const resetState = () => {
  // 中止进行中的推理，避免关闭后回包写入已销毁状态
  if (chatAbort.value) {
    chatAbort.value.abort()
    chatAbort.value = null
  }
  messages.value = []
  activeSessionId.value = ''
  // 注意：不清空 inputMessage —— 草稿已持久化，下次打开自动恢复（F8）
  showSuggestions.value = false
  loading.value = false
}

// 加载历史会话
const loadSessions = async () => {
  try {
    // listChatSessions 已在 API 层解包，返回会话数组
    sessions.value = await listChatSessions()
  } catch (err) {
    console.error('获取历史会话失败:', err)
  }
}

// 选择会话
const handleSelectSession = async (sessionId) => {
  loading.value = true
  activeSessionId.value = sessionId
  try {
    // getChatSessionMessages 已在 API 层解包+归一化，返回前端 message 数组
    const list = await getChatSessionMessages(sessionId)
    messages.value = list
    if (list.length > 0) {
      const sess = sessions.value.find(s => s.sessionId === sessionId)
      if (sess) {
        currentSymbol.value = sess.symbol || 'BTC-USDT'
      }
    }
    scrollToBottom()
  } catch (err) {
    console.error('获取会话详情失败:', err)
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
      console.error('删除会话失败:', err)
      ElMessage.error('删除会话失败')
    }
  }
}

// 预热/代入初始消息
const handlePreseedMessage = async (msg) => {
  inputMessage.value = msg
  handleSendMessage()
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
        content: `### ⚙️ 自然语言 CEP 规则编译结果\n\n您输入的指令已成功翻译为 Flink CEP 引擎 JSON 中间体（**已通过 24 小时最大滑动窗口安全阻断门**）。\n\n系统将自动对该规则执行 30 天历史 Dry-Run，评估触发频次：`,
        viewSpec: JSON.stringify({
          type: 'GENERIC',
          title: 'Flink CEP JSON 规格书',
          data: compiledJson
        }),
        createdAt: new Date().toISOString()
      })
      scrollToBottom()

      // 编译成功后自动串联 30 天 Dry-Run，形成「编译→回放评估」闭环
      messages.value.push({
        messageId: 'cep-dryrun-loading-' + Date.now(),
        sender: 'system',
        content: `🔄 系统正在将编译好的规则部署至 Flink Local Mini-Cluster 中，抓取 ClickHouse 过去 30 天 1m 数据进行 Dry-run 中...`,
        createdAt: new Date().toISOString()
      })
      scrollToBottom()

      const dryRunRes = await dryRunCepRule({ compiledRuleJson: compiledJson })
      const dryResult = dryRunRes.data || dryRunRes

      // 移除加载中通知
      messages.value = messages.value.filter(m => !m.messageId.startsWith('cep-dryrun-loading-'))

      // 压入 Dry-run 诊断书
      messages.value.push({
        messageId: 'cep-dryrun-result-' + Date.now(),
        sender: 'agent',
        content: `### 📊 30天历史数据 Dry-Run 诊断评估报告\n\n- **规则匹配频次**: 近 30 天共触发 **${dryResult.triggerCount || 0}** 次异常检测警告。\n- **匹配健康评级**: **${dryResult.recommendationStatus || '健康'}**\n- **诊断意见**: ${dryResult.feedbackRecommendation || '该规则频率适中，适合注入主网生产集群。'}\n\n下方为真实触发时刻列表：`,
        // 真实呈现 dry-run 返回的触发时间戳；不再伪造 price/qty/maker 全 0 喂给成交脉冲图
        viewSpec: JSON.stringify({
          type: 'GENERIC',
          title: '触发时刻明细',
          data: { triggerCount: dryResult.triggerCount || 0, triggerTimestamps: dryResult.triggerTimestamps || [] }
        }),
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      loading.value = false
      return
    } catch (err) {
      messages.value = messages.value.filter(m => !m.messageId.startsWith('cep-dryrun-loading-'))
      messages.value.push({
        messageId: 'cep-err-' + Date.now(),
        sender: 'agent',
        content: `❌ **编译 CEP 规则安全阻断失败**：\n\n> ${err.message || err.data || '滑动窗口可能超过最大限制(24小时)，防止状态爆炸！'}\n\n请修改规则后重试。`,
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
        content: `❌ **反事实 What-If 沙箱模拟失败**：\n\n> ${err.message || '找不到指定的鲸鱼转移流水或价格数据'}`,
        createdAt: new Date().toISOString()
      })
      scrollToBottom()
      loading.value = false
      return
    }
  }

  // 3. 多轮标准 ReAct 推理调用后端大脑（可中止）
  chatAbort.value = new AbortController()
  try {
    // sendChatMessage 已在 API 层解包+归一化，直接返回前端 agent 消息
    const reply = await sendChatMessage({
      sessionId: activeSessionId.value,
      symbol: currentSymbol.value,
      message: content
    }, chatAbort.value.signal)
    messages.value.push(reply)
    if (reply.sessionId) {
      activeSessionId.value = reply.sessionId
    }
    // F9：仅新会话才刷新列表（拿到 title/messageCount）；既有会话避免每条消息全量重拉
    if (wasNewSession) loadSessions()
    scrollToBottom()
  } catch (err) {
    if (err?.code === 'ERR_CANCELED' || err?.name === 'CanceledError') {
      // 用户主动中止：留一条轻量提示，不当作故障
      messages.value.push({
        messageId: 'aborted-' + Date.now(),
        sender: 'system',
        content: '⏹️ 已中止本次推理。',
        createdAt: new Date().toISOString()
      })
    } else {
      console.error('发送聊天失败:', err)
      messages.value.push({
        messageId: 'err-' + Date.now(),
        sender: 'agent',
        content: `❌ **推理大脑执行故障**:\n\n> 智能决策模块在 Thought-Action-Observation 闭环计算中由于底层超时或异常断流。\n\n我们将平滑降级，提示您检查 ClickHouse 数据库或大模型 API Key。`,
        createdAt: new Date().toISOString()
      })
    }
    scrollToBottom()
  } finally {
    loading.value = false
    chatAbort.value = null
  }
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

// 格式化 helpers
const countToolSteps = (steps = []) => steps.filter(step => step.action && step.action !== 'final_answer').length

const scrollToBottom = () => {
  nextTick(() => {
    if (messagesContainer.value) {
      messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight
    }
  })
}

const handleClose = (done) => {
  done()
}

const hasValidViewSpec = (spec) => {
  if (!spec || spec === '{}') return false
  try {
    const obj = typeof spec === 'string' ? JSON.parse(spec) : spec
    return !!obj.type
  } catch (e) {
    return false
  }
}

const getViewSpecType = (spec) => {
  try {
    const obj = typeof spec === 'string' ? JSON.parse(spec) : spec
    return obj.type
  } catch (e) {
    return 'GENERIC'
  }
}

const getViewSpecTitle = (spec) => {
  try {
    const obj = typeof spec === 'string' ? JSON.parse(spec) : spec
    return obj.title || ''
  } catch (e) {
    return ''
  }
}

const getViewSpecData = (spec) => {
  try {
    const obj = typeof spec === 'string' ? JSON.parse(spec) : spec
    return obj.data || obj
  } catch (e) {
    return spec
  }
}

const formatJsonString = (str) => {
  try {
    const obj = typeof str === 'string' ? JSON.parse(str) : str
    return JSON.stringify(obj, null, 2)
  } catch (e) {
    return str
  }
}

const formatDateTime = (t) => {
  if (!t) return '—'
  const d = dayjs(t)
  // 守卫无效时间，避免渲染 "Invalid Date"；DD=月内日（dd 是星期缩写，曾导致显示异常）
  return d.isValid() ? d.format('MM-DD HH:mm') : '—'
}

const formatTimeOnly = (t) => {
  if (!t) return '—'
  const d = dayjs(t)
  return d.isValid() ? d.format('HH:mm:ss') : '—'
}
</script>

<style scoped lang="scss">
.collaboration-drawer {
  :deep(.el-drawer__body) {
    padding: 0 !important;
    background: #0b0f19;
  }
  /* 抽屉头部与暗色面板统一，消除「上白下黑」割裂感 */
  :deep(.el-drawer__header) {
    margin: 0;
    padding: 16px 20px;
    background: #0b0f19;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
    color: rgba(255, 255, 255, 0.92);
    font-family: var(--font-display);
    font-weight: 700;
    letter-spacing: 0.01em;
  }
  :deep(.el-drawer__title) {
    color: rgba(255, 255, 255, 0.92);
    font-size: 15px;
  }
  :deep(.el-drawer__close-btn) {
    color: rgba(255, 255, 255, 0.55);
  }
  :deep(.el-drawer__close-btn:hover) {
    color: #fff;
  }
}

.collaboration-container {
  display: grid;
  grid-template-columns: 240px 1fr;
  height: 100%;
  background: #0f172a;
}

/* 左侧 Sidebar */
.session-sidebar {
  background: rgba(15, 23, 42, 0.65);
  border-right: 1px solid rgba(255, 255, 255, 0.05);
  display: flex;
  flex-direction: column;
  height: 100%;

  .sidebar-header {
    padding: 16px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.04);

    .new-session-btn {
      width: 100%;
      background: linear-gradient(135deg, #8b5cf6, #c084fc);
      border: none;
      font-weight: 700;

      &:hover {
        opacity: 0.9;
        box-shadow: 0 0 12px rgba(139, 92, 246, 0.4);
      }
    }
  }

  .session-list-scroll {
    flex: 1;
  }

  .session-list {
    padding: 8px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .session-item {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 10px 12px;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.02);
    border: 1px solid rgba(255, 255, 255, 0.03);
    cursor: pointer;
    transition: all 0.2s ease;

    &:hover {
      background: rgba(255, 255, 255, 0.05);
      border-color: rgba(139, 92, 246, 0.2);
    }

    &.is-active {
      background: rgba(139, 92, 246, 0.12);
      border-color: rgba(139, 92, 246, 0.4);
      box-shadow: 0 0 10px rgba(139, 92, 246, 0.15);

      .symbol-badge {
        color: #e879f9;
      }
    }

    .session-item-body {
      display: flex;
      flex-direction: column;
      gap: 4px;
      flex: 1;
      overflow: hidden;

      .session-item-title {
        display: flex;
        align-items: center;
        gap: 6px;
        color: #e2e8f0;

        .icon {
          font-size: 14px;
          flex-shrink: 0;
        }

        .session-title-text {
          font-size: 12px;
          font-weight: 600;
          white-space: nowrap;
          overflow: hidden;
          text-overflow: ellipsis;
        }
      }

      .session-item-meta {
        display: flex;
        align-items: center;
        gap: 8px;
        flex-wrap: wrap;

        .symbol-badge {
          font-size: 10px;
          font-weight: 700;
          color: #a78bfa;
        }

        .msg-count {
          font-size: 10px;
          color: #64748b;
        }

        .session-item-time {
          font-size: 10px;
          color: #64748b;
          font-family: monospace;
        }
      }
    }

    .delete-session-btn {
      color: #64748b;
      padding: 4px;
      display: none;

      &:hover {
        color: #ef4444;
      }
    }

    &:hover .delete-session-btn {
      display: inline-block;
    }
  }

  .empty-sessions {
    text-align: center;
    font-size: 11px;
    color: #64748b;
    padding-top: 32px;
  }
}

/* 右侧聊天窗口 */
.chat-viewport {
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
  background: radial-gradient(circle at top right, rgba(139, 92, 246, 0.05), transparent 60%);
}

.chat-header {
  height: 52px;
  background: rgba(15, 23, 42, 0.45);
  border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  padding: 0 20px;
  display: flex;
  justify-content: space-between;
  align-items: center;

  .header-left {
    display: flex;
    align-items: center;
    gap: 10px;

    .status-indicator {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: #10b981;
      box-shadow: 0 0 8px #10b981;
    }

    .header-title {
      font-size: 14px;
      font-weight: 700;
      color: #f1f5f9;
    }

    .symbol-selector {
      width: 110px;
      margin-left: 8px;
      
      :deep(.el-input__wrapper) {
        background: rgba(15, 23, 42, 0.6) !important;
        border: 1px solid rgba(255, 255, 255, 0.1) !important;
        box-shadow: none !important;
      }
    }
  }

  .header-right {
    font-size: 11px;
    color: #64748b;
  }
}

.chat-messages-area {
  flex: 1;
  overflow-y: auto;
  padding: 24px;
  display: flex;
  flex-direction: column;
  gap: 20px;
  scroll-behavior: smooth;
}

/* 欢迎页 */
.welcome-box {
  max-width: 520px;
  margin: 60px auto 0 auto;
  text-align: center;
  background: rgba(30, 41, 59, 0.25);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 16px;
  padding: 32px;
  backdrop-filter: blur(8px);

  .welcome-icon {
    font-size: 40px;
    color: #a78bfa;
    margin-bottom: 16px;
    text-shadow: 0 0 20px rgba(167, 139, 250, 0.3);
  }

  h3 {
    margin: 0 0 10px 0;
    color: #f1f5f9;
    font-size: 18px;
  }

  p {
    font-size: 12px;
    color: #94a3b8;
    margin: 0 0 24px 0;
    line-height: 1.5;
  }

  .quick-commands {
    display: flex;
    flex-direction: column;
    gap: 10px;

    .command-card {
      background: rgba(15, 23, 42, 0.45);
      border: 1px solid rgba(255, 255, 255, 0.06);
      border-radius: 8px;
      padding: 10px 16px;
      cursor: pointer;
      display: flex;
      align-items: center;
      gap: 10px;
      font-size: 12px;
      color: #cbd5e1;
      transition: all 0.2s ease;

      &:hover {
        border-color: rgba(167, 139, 250, 0.4);
        background: rgba(167, 139, 250, 0.05);
        color: #a78bfa;
        transform: translateY(-2px);
      }
    }
  }
}

/* 气泡布局 */
.message-wrapper {
  display: flex;
  gap: 16px;
  max-width: 80%;

  .message-avatar {
    width: 32px;
    height: 32px;
    border-radius: 50%;
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid rgba(255, 255, 255, 0.08);
    display: flex;
    justify-content: center;
    align-items: center;
    color: #94a3b8;
    flex-shrink: 0;
    height: fit-content;
  }

  &.is-user {
    align-self: flex-end;
    flex-direction: row-reverse;

    .message-avatar {
      background: rgba(139, 92, 246, 0.15);
      border-color: rgba(139, 92, 246, 0.3);
      color: #c084fc;
    }

    .message-bubble {
      background: linear-gradient(135deg, rgba(139, 92, 246, 0.25), rgba(192, 132, 252, 0.15));
      border: 1px solid rgba(139, 92, 246, 0.3);
      color: #f8fafc;
    }
  }

  &.is-agent {
    align-self: flex-start;

    .message-avatar {
      background: rgba(167, 139, 250, 0.1);
      border-color: rgba(167, 139, 250, 0.25);
      color: #a78bfa;
    }

    .message-bubble {
      background: rgba(30, 41, 59, 0.45);
      border: 1px solid rgba(255, 255, 255, 0.05);
      color: #cbd5e1;
    }
  }
}

.message-bubble-wrapper {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
}

.message-bubble {
  border-radius: 12px;
  padding: 12px 16px;
  font-size: 13px;
  line-height: 1.6;
  box-shadow: 0 4px 15px rgba(0, 0, 0, 0.1);
  word-break: break-word;
}

.message-time {
  font-size: 9px;
  color: #64748b;
  align-self: flex-end;
  margin-right: 4px;
}
.is-user .message-time {
  align-self: flex-start;
  margin-left: 4px;
}

/* ReAct 手风琴 */
.react-accordion-container {
  margin-bottom: 8px;

  .agent-evidence-strip {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-bottom: 8px;
  }

  .evidence-pill {
    font-size: 11px;
    line-height: 1;
    color: #cbd5e1;
    padding: 6px 8px;
    border-radius: 999px;
    background: rgba(148, 163, 184, 0.12);
    border: 1px solid rgba(148, 163, 184, 0.18);

    &.fallback {
      color: #fbbf24;
      background: rgba(251, 191, 36, 0.1);
      border-color: rgba(251, 191, 36, 0.22);
    }
  }
  
  .react-collapse {
    border: none !important;
    background: transparent !important;

    :deep(.el-collapse-item__header) {
      background: rgba(15, 23, 42, 0.4) !important;
      border: 1px solid rgba(255, 255, 255, 0.05) !important;
      border-radius: 8px;
      height: 32px;
      padding: 0 12px;
      color: #a78bfa;
      font-size: 11px;
    }

    :deep(.el-collapse-item__wrap) {
      background: transparent !important;
      border: none !important;
    }

    :deep(.el-collapse-item__content) {
      padding: 8px 0 0 0 !important;
    }
  }

  .collapse-header {
    display: flex;
    align-items: center;
    gap: 6px;

    .gear-icon {
      font-size: 12px;
    }
  }

  .step-timeline {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding-left: 8px;
    border-left: 1px dashed rgba(167, 139, 250, 0.2);
  }

  .step-card {
    background: rgba(15, 23, 42, 0.55);
    border: 1px solid rgba(255, 255, 255, 0.04);
    border-radius: 8px;
    padding: 10px;
    /* F5（轻量版）：展开推理链时逐步骤淡入，模拟"推理逐步揭示" */
    animation: stepReveal 0.32s ease both;
    &:nth-child(1) { animation-delay: 0.02s; }
    &:nth-child(2) { animation-delay: 0.1s; }
    &:nth-child(3) { animation-delay: 0.18s; }
    &:nth-child(4) { animation-delay: 0.26s; }
    &:nth-child(5) { animation-delay: 0.34s; }
    &:nth-child(n + 6) { animation-delay: 0.42s; }

    .step-card-header {
      font-size: 11px;
      color: #c084fc;
      margin-bottom: 6px;
    }

    .step-field {
      margin-bottom: 6px;
      
      &:last-child {
        margin-bottom: 0;
      }

      .label {
        font-size: 10px;
        color: #64748b;
        display: block;
        margin-bottom: 2px;
      }

      .content-text {
        font-size: 11px;
        margin: 0;
        line-height: 1.4;
      }

      .thought-text {
        color: #94a3b8;
      }

      .code-box {
        font-family: monospace;
        color: #f472b6;
        background: rgba(15, 23, 42, 0.4);
        padding: 1px 4px;
        border-radius: 4px;
        font-size: 10px;
      }

      .observation-scroll {
        background: rgba(15, 23, 42, 0.8);
        border: 1px solid rgba(255, 255, 255, 0.03);
        border-radius: 4px;
        padding: 6px;

        .observation-pre {
          margin: 0;
          font-size: 9px;
          color: #10b981;
          line-height: 1.3;
        }
      }
    }
  }
}

/* 加载中状态 */
.loading-bubble {
  display: flex;
  align-items: center;
  gap: 12px;
  
  .pulse-text {
    font-size: 12px;
    color: #a78bfa;
    animation: textPulse 1.5s infinite ease-in-out;
  }

  .elapsed-badge {
    margin-left: auto;
    font-size: 10px;
    color: #64748b;
    background: rgba(148, 163, 184, 0.1);
    border-radius: 999px;
    padding: 2px 8px;
  }
}

.dot-flashing {
  position: relative;
  width: 6px;
  height: 6px;
  border-radius: 3px;
  background-color: #a78bfa;
  color: #a78bfa;
  animation: dotFlashing 1s infinite linear;
  margin-left: 12px;
}

/* 底部输入框 */
.chat-input-area {
  padding: 16px 24px 24px 24px;
  background: rgba(15, 23, 42, 0.45);
  border-top: 1px solid rgba(255, 255, 255, 0.05);
  position: relative;

  .input-form {
    background: rgba(15, 23, 42, 0.6);
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 12px;
    overflow: hidden;
    padding: 6px 12px;
    transition: all 0.3s ease;

    &:focus-within {
      border-color: rgba(139, 92, 246, 0.5);
      box-shadow: 0 0 12px rgba(139, 92, 246, 0.25);
    }
  }

  .chat-input-field {
    :deep(.el-textarea__inner) {
      background: transparent !important;
      border: none !important;
      box-shadow: none !important;
      color: #f1f5f9;
      font-size: 13px;
      padding: 6px 0;
      resize: none;
    }
  }

  .input-actions {
    display: flex;
    justify-content: space-between;
    align-items: center;
    border-top: 1px solid rgba(255, 255, 255, 0.04);
    padding-top: 6px;
    margin-top: 4px;

    .tips {
      font-size: 9px;
      color: #64748b;
    }

    .send-btn {
      background: linear-gradient(135deg, #8b5cf6, #c084fc);
      border: none;
      font-weight: 700;
      height: 28px;
      padding: 0 12px;
      font-size: 11px;
    }
  }
}

/* 斜杠指令集 suggestion */
.slash-suggestions {
  position: absolute;
  bottom: 100%;
  left: 24px;
  right: 24px;
  background: rgba(15, 23, 42, 0.95);
  border: 1px solid rgba(139, 92, 246, 0.3);
  border-radius: 12px;
  box-shadow: 0 -4px 20px rgba(0, 0, 0, 0.4);
  padding: 8px 0;
  margin-bottom: 8px;
  z-index: 10;
  backdrop-filter: blur(12px);

  .suggestion-header {
    font-size: 10px;
    color: #a78bfa;
    padding: 6px 12px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.05);
    margin-bottom: 4px;
    display: flex;
    align-items: center;
    gap: 6px;
    font-weight: 700;
  }

  .suggestion-item {
    padding: 8px 16px;
    cursor: pointer;
    display: flex;
    justify-content: space-between;
    align-items: center;
    transition: all 0.2s ease;

    &:hover {
      background: rgba(139, 92, 246, 0.15);
    }

    .cmd-text {
      color: #e879f9;
      font-size: 12px;
    }

    .cmd-desc {
      color: #94a3b8;
      font-size: 11px;
    }
  }
}

/* Markdown 渲染（markdown-it 标准标签，作用域限定在消息正文内） */
.message-content {
  :deep(h1),
  :deep(h2),
  :deep(h3),
  :deep(h4),
  :deep(h5),
  :deep(h6) {
    font-weight: 700;
    color: #e879f9;
    margin: 10px 0 6px 0;
    line-height: 1.3;
  }
  :deep(h1) { font-size: 16px; }
  :deep(h2) { font-size: 14px; }
  :deep(h3),
  :deep(h4) { font-size: 13px; color: #c084fc; }
  :deep(h5),
  :deep(h6) { font-size: 12px; color: #c084fc; }

  :deep(p) {
    margin: 6px 0;
  }
  :deep(strong) {
    color: #a78bfa;
    text-shadow: 0 0 6px rgba(167, 139, 250, 0.4);
  }
  :deep(em) {
    color: #cbd5e1;
  }
  :deep(a) {
    color: #60a5fa;
    text-decoration: none;
    &:hover { text-decoration: underline; }
  }

  :deep(ul),
  :deep(ol) {
    margin: 6px 0;
    padding-left: 20px;
  }
  :deep(ul) { list-style-type: square; }
  :deep(ol) { list-style-type: decimal; }
  :deep(li) {
    margin-bottom: 4px;
  }

  /* 行内代码 */
  :deep(code) {
    background: rgba(15, 23, 42, 0.5);
    border: 1px solid rgba(255, 255, 255, 0.06);
    border-radius: 4px;
    padding: 1px 5px;
    color: #f472b6;
    font-family: monospace;
    font-size: 11px;
  }
  /* 多行代码块 */
  :deep(pre) {
    background: rgba(15, 23, 42, 0.85);
    border: 1px solid rgba(255, 255, 255, 0.06);
    border-radius: 8px;
    padding: 10px 12px;
    overflow-x: auto;
    margin: 8px 0;

    code {
      background: transparent;
      border: none;
      padding: 0;
      color: #34d399;
      font-size: 11px;
      line-height: 1.5;
    }
  }

  :deep(blockquote) {
    margin: 6px 0;
    padding: 4px 0 4px 10px;
    border-left: 3px solid rgba(139, 92, 246, 0.4);
    color: #94a3b8;
    font-style: italic;
  }

  /* 表格 */
  :deep(table) {
    border-collapse: collapse;
    margin: 8px 0;
    width: 100%;
    font-size: 11px;
  }
  :deep(th),
  :deep(td) {
    border: 1px solid rgba(255, 255, 255, 0.08);
    padding: 5px 8px;
    text-align: left;
  }
  :deep(th) {
    background: rgba(139, 92, 246, 0.12);
    color: #e2e8f0;
    font-weight: 700;
  }

  :deep(hr) {
    border: none;
    border-top: 1px solid rgba(255, 255, 255, 0.08);
    margin: 10px 0;
  }
}

.inline-view-renderer {
  margin-top: 10px;
}

/* Animations */
.spinning {
  animation: spin 3s infinite linear;
}
@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

@keyframes textPulse {
  0%, 100% { opacity: 0.7; }
  50% { opacity: 1; }
}

@keyframes stepReveal {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: translateY(0); }
}

@keyframes dotFlashing {
  0% { background-color: #a78bfa; }
  50%, 100% { background-color: rgba(167, 139, 250, 0.2); }
}

.font-mono {
  font-family: monospace;
}
.font-bold {
  font-weight: 700;
}
.text-glow {
  color: #a78bfa;
  text-shadow: 0 0 6px rgba(167, 139, 250, 0.4);
}
</style>
