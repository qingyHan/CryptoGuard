import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { nextTick } from 'vue'
import ChatPanel from './ChatPanel.vue'

const cognitionApi = vi.hoisted(() => ({
  sendChatMessage: vi.fn(),
  streamChatMessage: vi.fn(),
  listChatSessions: vi.fn(),
  getChatSessionMessages: vi.fn(),
  deleteChatSession: vi.fn(),
  trackKpiEvent: vi.fn(),
  compileCepRule: vi.fn(),
  dryRunCepRule: vi.fn(),
  replaySandbox: vi.fn()
}))
const clipboardWrite = vi.fn()

vi.mock('@/api/cognition', () => cognitionApi)

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessage: {
      success: vi.fn(),
      error: vi.fn(),
      info: vi.fn(),
      warning: vi.fn()
    },
    ElMessageBox: {
      confirm: vi.fn()
    }
  }
})

const ButtonStub = {
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\', $event)"><slot /></button>'
}

const InputStub = {
  props: ['modelValue'],
  emits: ['update:modelValue', 'input'],
  template: `
    <textarea
      :value="modelValue"
      @input="$emit('update:modelValue', $event.target.value); $emit('input', $event.target.value)"
    />
  `
}

const Passthrough = {
  template: '<div><slot name="title" /><slot /></div>'
}

const stubs = {
  'el-button': ButtonStub,
  'el-input': InputStub,
  'el-select': Passthrough,
  'el-option': { template: '<span />' },
  'el-scrollbar': Passthrough,
  'el-icon': Passthrough,
  'el-collapse': Passthrough,
  'el-collapse-item': Passthrough,
  DynamicViewRenderer: {
    props: ['type', 'title', 'symbol', 'data'],
    template: '<section class="dynamic-view-stub">{{ type }} {{ title }} {{ symbol }}</section>'
  },
  ChatSessionList: {
    name: 'ChatSessionList',
    props: ['sessions', 'activeSessionId'],
    emits: ['create', 'select', 'delete'],
    template: '<aside class="chat-session-list-stub" />'
  },
  ChatComposer: {
    name: 'ChatComposer',
    props: ['modelValue', 'loading', 'showSuggestions', 'suggestions'],
    emits: ['update:modelValue', 'input', 'send', 'stop', 'select-suggestion'],
    template: '<section class="chat-composer-stub" />'
  },
  ChatMessageList: {
    name: 'ChatMessageList',
    props: ['messages', 'loading', 'loadingStage', 'loadingElapsed', 'symbol', 'quickCommands'],
    emits: ['apply-command', 'feedback'],
    template: `
      <section class="chat-message-list-stub">
        <span v-for="message in messages" :key="message.messageId">{{ message.content }}</span>
        <span v-if="loading">{{ loadingStage }} {{ loadingElapsed }}s</span>
      </section>
    `
  },
  ChatStepTimeline: {
    name: 'ChatStepTimeline',
    props: ['steps', 'isTemplateFallback', 'fallbackReason'],
    template: '<section class="chat-step-timeline-stub">{{ steps.length }} steps</section>'
  },
  Plus: { template: '<span />' },
  Delete: { template: '<span />' },
  ChatLineRound: { template: '<span />' },
  Cpu: { template: '<span />' },
  Aim: { template: '<span />' },
  Histogram: { template: '<span />' },
  User: { template: '<span />' }
}

const mountPanel = async (context = {}) => {
  const wrapper = shallowMount(ChatPanel, {
    props: {
      context: {
        symbol: 'BTCUSDT',
        ...context
      }
    },
    global: { stubs }
  })

  await flushPromises()
  await nextTick()
  return wrapper
}

function installMemoryStorage() {
  const store = new Map()
  const mock = {
    getItem: (key) => (store.has(key) ? store.get(key) : null),
    setItem: (key, value) => {
      store.set(key, String(value))
    },
    removeItem: (key) => {
      store.delete(key)
    },
    clear: () => {
      store.clear()
    },
    key: (index) => Array.from(store.keys())[index] ?? null,
    get length() {
      return store.size
    }
  }
  vi.stubGlobal('localStorage', mock)
}

describe('ChatPanel characterization', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    clipboardWrite.mockResolvedValue(undefined)
    installMemoryStorage()
    vi.stubGlobal('navigator', { clipboard: { writeText: clipboardWrite } })
    localStorage.clear()
    cognitionApi.listChatSessions.mockResolvedValue([])
    cognitionApi.getChatSessionMessages.mockResolvedValue([])
    cognitionApi.sendChatMessage.mockResolvedValue({
      messageId: 'agent-1',
      sessionId: 'session-new',
      sender: 'agent',
      content: '已完成诊断',
      grounded: true,
      evidenceCount: 2,
      dataMissingReason: null,
      isTemplateFallback: false,
      fallbackReason: null,
      steps: [{ action: 'query_kline' }, { action: 'final_answer' }],
      createdAt: '2026-06-18T00:01:00Z'
    })
    cognitionApi.streamChatMessage.mockResolvedValue({
      messageId: 'agent-1',
      sessionId: 'session-new',
      sender: 'agent',
      content: '已完成诊断',
      grounded: true,
      evidenceCount: 2,
      dataMissingReason: null,
      isTemplateFallback: false,
      fallbackReason: null,
      steps: [{ action: 'query_kline' }, { action: 'final_answer' }],
      createdAt: '2026-06-18T00:01:00Z'
    })
    cognitionApi.trackKpiEvent.mockResolvedValue()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('loads sessions when opened and renders selected conversation details', async () => {
    cognitionApi.listChatSessions.mockResolvedValue([
      {
        sessionId: 'session-abc12345-long',
        title: 'BTC 诊断',
        symbol: 'BTC-USDT',
        messageCount: 2,
        updatedAt: '2026-06-18T00:00:00Z'
      }
    ])
    cognitionApi.getChatSessionMessages.mockResolvedValue([
      {
        messageId: 'user-1',
        sender: 'user',
        content: '看一下 BTC',
        createdAt: '2026-06-18T00:00:01Z'
      },
      {
        messageId: 'agent-1',
        sender: 'agent',
        content: '### 诊断结论',
        createdAt: '2026-06-18T00:00:02Z',
        steps: [
          {
            stepNumber: 1,
            durationMs: 12,
            thought: '读取行情',
            action: 'query_market',
            actionInput: '{"symbol":"BTC-USDT"}',
            observation: '{"price":100}'
          },
          {
            stepNumber: 2,
            durationMs: 8,
            thought: '形成结论',
            action: 'final_answer',
            observation: 'ok'
          }
        ],
        viewSpec: JSON.stringify({
          type: 'ORDERBOOK_SNAPSHOT',
          title: '盘口快照',
          data: { bids: [[100, 1]], asks: [[101, 2]] }
        })
      }
    ])

    const wrapper = await mountPanel()

    expect(wrapper.find('.copilot-conversation').exists()).toBe(true)
    expect(wrapper.find('.drawer-stub').exists()).toBe(false)
    expect(cognitionApi.listChatSessions).toHaveBeenCalledTimes(1)
    const sessionList = wrapper.findComponent({ name: 'ChatSessionList' })
    expect(sessionList.exists()).toBe(true)
    expect(sessionList.props('sessions')).toEqual([
      {
        sessionId: 'session-abc12345-long',
        title: 'BTC 诊断',
        symbol: 'BTC-USDT',
        messageCount: 2,
        updatedAt: '2026-06-18T00:00:00Z'
      }
    ])
    expect(sessionList.props('activeSessionId')).toBe('')

    await sessionList.vm.$emit('select', 'session-abc12345-long')
    await flushPromises()
    await nextTick()

    expect(cognitionApi.getChatSessionMessages).toHaveBeenCalledWith('session-abc12345-long')
    expect(sessionList.props('activeSessionId')).toBe('session-abc12345-long')
    expect(wrapper.text()).toContain('Trace session-…long')
    const traceButton = wrapper.find('.trace-button')
    expect(traceButton.attributes('title')).toContain('session-abc12345-long')
    await traceButton.trigger('click')
    expect(clipboardWrite).toHaveBeenCalledWith('session-abc12345-long')
    expect(wrapper.text()).toContain('看一下 BTC')
    const messageList = wrapper.findComponent({ name: 'ChatMessageList' })
    expect(messageList.exists()).toBe(true)
    expect(messageList.props('messages')).toHaveLength(2)
    expect(messageList.props('messages')[0]).toMatchObject({
      messageId: 'user-1',
      sender: 'user',
      content: '看一下 BTC'
    })
    expect(messageList.props('messages')[1]).toMatchObject({
      messageId: 'agent-1',
      sender: 'agent',
      content: '### 诊断结论',
      steps: [
        {
          stepNumber: 1,
          durationMs: 12,
          thought: '读取行情',
          action: 'query_market',
          actionInput: '{"symbol":"BTC-USDT"}',
          observation: '{"price":100}'
        },
        {
          stepNumber: 2,
          durationMs: 8,
          thought: '形成结论',
          action: 'final_answer',
          observation: 'ok'
        }
      ],
      viewSpec: JSON.stringify({
        type: 'ORDERBOOK_SNAPSHOT',
        title: '盘口快照',
        data: { bids: [[100, 1]], asks: [[101, 2]] }
      })
    })
    expect(messageList.props('symbol')).toBe('BTC-USDT')
  })

  it('sends a standard chat message, appends the reply, and refreshes new-session list metadata', async () => {
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '请诊断当前行情')
    await composer.vm.$emit('input', '请诊断当前行情')
    await composer.vm.$emit('send')
    await flushPromises()
    await nextTick()

    expect(cognitionApi.streamChatMessage).toHaveBeenCalledWith(
      {
        sessionId: expect.stringMatching(/^session-/),
        symbol: 'BTC-USDT',
        message: '请诊断当前行情',
        requestId: expect.any(String)
      },
      expect.objectContaining({ signal: expect.any(AbortSignal), onEvent: expect.any(Function) })
    )
    expect(cognitionApi.sendChatMessage).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('请诊断当前行情')
    expect(wrapper.text()).toContain('已完成诊断')
    expect(wrapper.text()).toContain('Trace session-new')
    expect(cognitionApi.listChatSessions).toHaveBeenCalledTimes(2)
    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith({
      eventType: 'agent_chat_response',
      alertId: null,
      symbol: 'BTC-USDT',
      latencyMs: expect.any(Number),
      extra: expect.objectContaining({
        source: 'agent-chat',
        sessionId: 'session-new',
        messageId: 'agent-1',
        grounded: true,
        evidenceCount: 2,
        dataMissingReason: null,
        isTemplateFallback: false,
        fallbackReason: null,
        stepCount: 2,
        decisionTraceId: 'agent:session-new:agent-1',
        decisionTriggerTimestamp: Date.parse('2026-06-18T00:01:00Z')
      })
    })
    const responseKpiEvent = cognitionApi.trackKpiEvent.mock.calls.find(
      ([event]) => event.eventType === 'agent_chat_response'
    )?.[0]
    const responseTraceId = responseKpiEvent.extra.decisionTraceId
    const responseTriggerTs = responseKpiEvent.extra.decisionTriggerTimestamp

    const messageList = wrapper.findComponent({ name: 'ChatMessageList' })
    await messageList.vm.$emit('feedback', {
      message: messageList.props('messages').find((message) => message.sender === 'agent'),
      feedback: 'HELPFUL'
    })
    await flushPromises()

    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith({
      eventType: 'agent_chat_feedback',
      alertId: null,
      symbol: 'BTC-USDT',
      latencyMs: null,
      extra: {
        source: 'agent-chat',
        sessionId: 'session-new',
        messageId: 'agent-1',
        feedback: 'HELPFUL',
        grounded: true,
        evidenceCount: 2,
        dataMissingReason: null,
        isTemplateFallback: false,
        fallbackReason: null,
        decisionTraceId: responseTraceId,
        decisionTriggerTimestamp: responseTriggerTs
      }
    })

    await messageList.vm.$emit('feedback', {
      message: messageList.props('messages').find((message) => message.sender === 'agent'),
      feedback: 'ADOPTED',
      grounded: true,
      evidenceCount: 2,
      dataMissingReason: null
    })
    await flushPromises()

    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith({
      eventType: 'agent_chat_feedback',
      alertId: null,
      symbol: 'BTC-USDT',
      latencyMs: null,
      extra: {
        source: 'agent-chat',
        sessionId: 'session-new',
        messageId: 'agent-1',
        feedback: 'ADOPTED',
        grounded: true,
        evidenceCount: 2,
        dataMissingReason: null,
        isTemplateFallback: false,
        fallbackReason: null,
        decisionTraceId: responseTraceId,
        decisionTriggerTimestamp: responseTriggerTs
      }
    })
  })

  it('preserves alert context in the banner and decision-quality events', async () => {
    const wrapper = await mountPanel({
      kind: 'ALERT',
      symbol: 'ETHUSDT',
      initialMessage: '请继续复核追因证据',
      alertId: 'alert-42',
      label: '来自智能追因 · ETH-USDT · Trace trace-42'
    })

    expect(wrapper.text()).toContain('来自智能追因 · ETH-USDT · Trace trace-42')
    expect(wrapper.text()).toContain('告警 alert-42')
    expect(wrapper.emitted('context-consumed')).toHaveLength(1)
    expect(cognitionApi.streamChatMessage).toHaveBeenCalledWith(
      {
        sessionId: expect.stringMatching(/^session-/),
        symbol: 'ETH-USDT',
        message: '请继续复核追因证据',
        requestId: expect.any(String)
      },
      expect.objectContaining({ signal: expect.any(AbortSignal), onEvent: expect.any(Function) })
    )
    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith(
      expect.objectContaining({
        eventType: 'agent_chat_response',
        alertId: 'alert-42',
        symbol: 'ETH-USDT'
      })
    )
  })

  it('shows slash suggestions and applies a selected shortcut into the input area', async () => {
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '/')
    await composer.vm.$emit('input', '/')
    await nextTick()

    expect(composer.props('showSuggestions')).toBe(true)
    expect(composer.props('suggestions')[0]).toMatchObject({
      cmd: '/rule ',
      desc: expect.stringContaining('自然语言CEP编译')
    })

    await composer.vm.$emit('select-suggestion', composer.props('suggestions')[0])
    await nextTick()

    expect(composer.props('modelValue')).toBe('/rule ')
    expect(composer.props('showSuggestions')).toBe(false)
  })

  it('passes quick commands to the welcome panel and applies selected welcome command', async () => {
    const wrapper = await mountPanel()
    const messageList = wrapper.findComponent({ name: 'ChatMessageList' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    expect(messageList.exists()).toBe(true)
    expect(messageList.props('quickCommands')).toEqual([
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
    ])

    await messageList.vm.$emit('apply-command', '/replay 0xbc3a67d6db6c382f')
    await nextTick()

    expect(composer.props('modelValue')).toBe('/replay 0xbc3a67d6db6c382f')
  })

  it('renders CEP dry-run evidence without claiming Flink deployment or invented health fields', async () => {
    cognitionApi.compileCepRule.mockResolvedValue({ data: '{"ruleName":"rule-1"}' })
    cognitionApi.dryRunCepRule.mockResolvedValue({
      data: {
        status: 'NO_MATCHES',
        engine: 'DETERMINISTIC_TWO_STEP_APPROXIMATION',
        totalTriggers: 0,
        triggerFrequencyPerDay: 0,
        sampleBars: 1440,
        observedDays: 1,
        matchedTimes: [],
        diagnostics: '观测窗口内没有匹配',
        limitations: ['仅支持 1–2 步规则', '不等价于 Flink CEP 运行时']
      }
    })
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '/rule BTC 5分钟上涨 3%')
    await composer.vm.$emit('input', '/rule BTC 5分钟上涨 3%')
    await composer.vm.$emit('send')
    await flushPromises()
    await nextTick()

    const messages = wrapper.findComponent({ name: 'ChatMessageList' }).props('messages')
    const report = messages.find((message) => message.messageId.startsWith('cep-dryrun-result-'))
    const viewSpec = JSON.parse(report.viewSpec)

    expect(report.content).toContain('NO_MATCHES')
    expect(report.content).toContain('1440 条')
    expect(report.content).toContain('不表示规则已部署')
    expect(report.content).not.toContain('适合注入主网生产集群')
    expect(report.content).not.toContain('Local Mini-Cluster')
    expect(viewSpec.data).toMatchObject({
      totalTriggers: 0,
      matchedTimes: [],
      sampleBars: 1440,
      observedDays: 1
    })
  })

  it('falls back once with the identical request id before any stream event arrives', async () => {
    const transportError = new Error('chat_stream_failed:503')
    transportError.streamFallbackAllowed = true
    cognitionApi.streamChatMessage.mockRejectedValue(transportError)
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '请诊断当前行情')
    await composer.vm.$emit('input', '请诊断当前行情')
    await composer.vm.$emit('send')
    await flushPromises()

    const streamPayload = cognitionApi.streamChatMessage.mock.calls[0][0]
    expect(cognitionApi.sendChatMessage).toHaveBeenCalledWith(
      streamPayload,
      expect.any(AbortSignal)
    )
    expect(streamPayload.requestId).toEqual(expect.any(String))
    expect(wrapper.text()).toContain('已完成诊断')
  })

  it('does not fall back after a protocol failure before the first accepted event', async () => {
    const protocolError = new Error('chat_stream_protocol_error:invalid_frame')
    protocolError.streamFallbackAllowed = false
    cognitionApi.streamChatMessage.mockRejectedValue(protocolError)
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '请诊断当前行情')
    await composer.vm.$emit('input', '请诊断当前行情')
    await composer.vm.$emit('send')
    await flushPromises()

    expect(cognitionApi.sendChatMessage).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('推理流已中断')
  })

  it('does not replay a stream after it has acknowledged the persisted session', async () => {
    cognitionApi.streamChatMessage.mockImplementation(async (_payload, options) => {
      options.onEvent('session', {
        sequence: 1,
        payload: { sessionId: 'session-streamed' }
      })
      throw new Error('chat_stream_missing_final')
    })
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '请诊断当前行情')
    await composer.vm.$emit('input', '请诊断当前行情')
    await composer.vm.$emit('send')
    await flushPromises()

    expect(cognitionApi.sendChatMessage).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('推理流已中断')
    expect(wrapper.text()).toContain('Trace session-streamed')
  })

  it('passes loading stage and elapsed seconds to the loading bubble while waiting', async () => {
    cognitionApi.streamChatMessage.mockReturnValue(new Promise(() => {}))
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })

    await composer.vm.$emit('update:modelValue', '请持续分析')
    await composer.vm.$emit('input', '请持续分析')
    await composer.vm.$emit('send')
    await nextTick()

    const messageList = wrapper.findComponent({ name: 'ChatMessageList' })
    expect(messageList.exists()).toBe(true)
    expect(messageList.props('loading')).toBe(true)
    expect(messageList.props('loadingStage')).toBe('正在理解你的问题…')
    expect(messageList.props('loadingElapsed')).toBe(0)
  })
})
