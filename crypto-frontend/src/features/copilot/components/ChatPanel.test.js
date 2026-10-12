import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { nextTick } from 'vue'
import { ElMessageBox } from 'element-plus'
import ChatPanel from './ChatPanel.vue'
import CopilotWorkspace from '../CopilotWorkspace.vue'
import { createPinia } from 'pinia'
import { createRouter, createMemoryHistory } from 'vue-router'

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
    localStorage.setItem('user_profile', JSON.stringify({ userId: 1 }))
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

  it('toggles history without reloading, sending, or replacing the current conversation', async () => {
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    const originalComposer = composer.vm
    composer.vm.$emit('update:modelValue', '未发送的草稿')
    await nextTick()
    const requests = cognitionApi.listChatSessions.mock.calls.length
    expect(sidebar.attributes('style')).toContain('display: none')
    const toggle = wrapper.find('.history-toggle')
    expect(toggle.attributes('aria-expanded')).toBe('false')
    await toggle.trigger('click')
    expect(toggle.attributes('aria-expanded')).toBe('true')
    expect(sidebar.attributes('style') || '').not.toContain('display: none')
    await wrapper.setProps({ docked: true })
    expect(wrapper.find('.history-toggle').exists()).toBe(false)
    expect(sidebar.attributes('style')).toContain('display: none')
    await wrapper.setProps({ docked: false })
    expect(wrapper.find('.history-toggle').attributes('aria-expanded')).toBe('true')
    await wrapper.find('.history-toggle').trigger('click')
    expect(sidebar.attributes('style')).toContain('display: none')
    expect(wrapper.findComponent({ name: 'ChatComposer' }).vm).toBe(originalComposer)
    expect(composer.props('modelValue')).toBe('未发送的草稿')
    expect(cognitionApi.listChatSessions).toHaveBeenCalledTimes(requests)
    expect(cognitionApi.streamChatMessage).not.toHaveBeenCalled()
    expect(cognitionApi.sendChatMessage).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('keeps a real chat request alive across workspace modes and aborts it on unmount', async () => {
    let requestSignal
    cognitionApi.streamChatMessage.mockImplementationOnce((_payload, { signal }) => {
      requestSignal = signal
      return new Promise((_resolve, reject) => {
        signal.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError')))
      })
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/copilot', name: 'Copilot', component: { template: '<div />' } },
        { path: '/market', name: 'Market', component: { template: '<div />' } }
      ]
    })
    await router.push('/copilot')
    const wrapper = shallowMount(CopilotWorkspace, {
      global: {
        plugins: [createPinia(), router],
        stubs: {
          ...stubs,
          ChatPanel: false,
          PageShell: { template: '<main><slot name="actions" /><slot /></main>' }
        }
      }
    })
    await flushPromises()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    composer.vm.$emit('update:modelValue', '核对已有证据')
    composer.vm.$emit('send')
    await flushPromises()
    const originalPanel = wrapper.findComponent(ChatPanel).vm.$.uid
    await router.push('/market')
    await wrapper.setProps({ docked: true })
    expect(requestSignal.aborted).toBe(false)
    await router.push('/copilot')
    await wrapper.setProps({ docked: false })
    expect(wrapper.findComponent(ChatPanel).vm.$.uid).toBe(originalPanel)
    expect(cognitionApi.streamChatMessage).toHaveBeenCalledTimes(1)
    expect(requestSignal.aborted).toBe(false)
    wrapper.unmount()
    expect(requestSignal.aborted).toBe(true)
    await flushPromises()
  })

  it('prefills a contextual command before history resolves without executing it or replacing edits', async () => {
    let resolveHistory
    cognitionApi.listChatSessions.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveHistory = resolve
      })
    )
    localStorage.setItem('copilot:chat:draft:user:1', '已有草稿')
    const wrapper = await mountPanel({ initialMessage: '/rule 检查价格异常' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    expect(composer.props('modelValue')).toBe('/rule 检查价格异常')
    expect(wrapper.emitted('context-consumed')).toHaveLength(1)
    composer.vm.$emit('update:modelValue', '用户修改后的问题')
    await nextTick()
    resolveHistory([])
    await flushPromises()
    expect(composer.props('modelValue')).toBe('用户修改后的问题')
    expect(cognitionApi.streamChatMessage).not.toHaveBeenCalled()
    expect(cognitionApi.sendChatMessage).not.toHaveBeenCalled()
    expect(cognitionApi.compileCepRule).not.toHaveBeenCalled()
    expect(cognitionApi.replaySandbox).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('restores a saved draft without starting an investigation', async () => {
    localStorage.setItem('copilot:chat:draft:user:1', '待确认的问题')
    const wrapper = await mountPanel()
    expect(wrapper.findComponent({ name: 'ChatComposer' }).props('modelValue')).toBe('待确认的问题')
    expect(wrapper.emitted('context-consumed')).toBeUndefined()
    expect(cognitionApi.streamChatMessage).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('isolates drafts across accounts and never restores the unowned legacy draft', async () => {
    localStorage.setItem('copilot:chat:draft', '旧版私有问题')
    localStorage.setItem('copilot:chat:draft:user:1', '账号一的问题')
    localStorage.setItem('user_profile', JSON.stringify({ userId: 2 }))
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    expect(composer.props('modelValue')).toBe('')
    composer.vm.$emit('input', '账号二的问题')
    expect(localStorage.getItem('copilot:chat:draft:user:2')).toBe('账号二的问题')
    localStorage.setItem('user_profile', JSON.stringify({ userId: 1 }))
    composer.vm.$emit('input', '迟到的输入')
    expect(localStorage.getItem('copilot:chat:draft:user:1')).toBe('账号一的问题')
    expect(localStorage.getItem('copilot:chat:draft:user:2')).toBe('账号二的问题')
    wrapper.unmount()
  })

  it.each([null, { userId: '1' }, { userId: -1 }])(
    'does not persist drafts without a valid owner: %j',
    async (profile) => {
      localStorage.setItem('user_profile', JSON.stringify(profile))
      const wrapper = await mountPanel()
      wrapper.findComponent({ name: 'ChatComposer' }).vm.$emit('input', '临时输入')
      expect(localStorage.length).toBe(1)
      wrapper.unmount()
    }
  )

  it('ignores out-of-order history results and does not unlock the newer request', async () => {
    const pending = new Map()
    cognitionApi.getChatSessionMessages.mockImplementation(
      (id) => new Promise((resolve) => pending.set(id, resolve))
    )
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    sidebar.vm.$emit('select', 'old')
    sidebar.vm.$emit('select', 'new')
    await nextTick()
    pending.get('old')([{ messageId: 'old-message', sender: 'user', content: '旧内容' }])
    await flushPromises()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    expect(composer.props('loading')).toBe(true)
    expect(wrapper.text()).not.toContain('旧内容')
    pending.get('new')([{ messageId: 'new-message', sender: 'user', content: '新内容' }])
    await flushPromises()
    expect(wrapper.text()).toContain('新内容')
    expect(sidebar.props('activeSessionId')).toBe('new')
    expect(composer.props('loading')).toBe(false)
    wrapper.unmount()
  })

  it('does not repopulate a new conversation from a pending history response', async () => {
    let resolveHistory
    cognitionApi.getChatSessionMessages.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveHistory = resolve
      })
    )
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    sidebar.vm.$emit('select', 'old')
    sidebar.vm.$emit('create')
    resolveHistory([{ messageId: 'late', sender: 'user', content: '迟到历史' }])
    await flushPromises()
    expect(sidebar.props('activeSessionId')).toBe('')
    expect(wrapper.text()).not.toContain('迟到历史')
    expect(wrapper.findComponent({ name: 'ChatComposer' }).props('loading')).toBe(false)
    wrapper.unmount()
  })

  it('keeps an in-flight investigation in its original conversation until stopped', async () => {
    cognitionApi.streamChatMessage.mockImplementationOnce(
      (_payload, { signal }) =>
        new Promise((_resolve, reject) => {
          signal.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError')))
        })
    )
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    sidebar.vm.$emit('select', 'original')
    await flushPromises()
    composer.vm.$emit('update:modelValue', '检查当前证据')
    composer.vm.$emit('send')
    await nextTick()
    sidebar.vm.$emit('select', 'other')
    sidebar.vm.$emit('create')
    sidebar.vm.$emit('delete', 'original')
    await flushPromises()
    expect(sidebar.props('activeSessionId')).toBe('original')
    expect(cognitionApi.getChatSessionMessages).toHaveBeenCalledTimes(1)
    expect(cognitionApi.deleteChatSession).not.toHaveBeenCalled()
    expect(ElMessageBox.confirm).not.toHaveBeenCalled()
    expect(composer.props('loading')).toBe(true)
    composer.vm.$emit('stop')
    await flushPromises()
    expect(composer.props('loading')).toBe(false)
    expect(wrapper.text()).toContain('服务端是否已停止或保存结果尚未确认')
    sidebar.vm.$emit('select', 'other')
    await flushPromises()
    expect(sidebar.props('activeSessionId')).toBe('other')
    wrapper.unmount()
  })

  it('rechecks running state when a pending delete confirmation resolves', async () => {
    let confirmDeletion
    ElMessageBox.confirm.mockReturnValueOnce(
      new Promise((resolve) => {
        confirmDeletion = resolve
      })
    )
    cognitionApi.streamChatMessage.mockImplementationOnce(
      (_payload, { signal }) =>
        new Promise((_resolve, reject) => {
          signal.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError')))
        })
    )
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    sidebar.vm.$emit('select', 'original')
    await flushPromises()
    sidebar.vm.$emit('delete', 'original')
    composer.vm.$emit('update:modelValue', '检查当前证据')
    composer.vm.$emit('send')
    confirmDeletion('confirm')
    await flushPromises()
    expect(cognitionApi.deleteChatSession).not.toHaveBeenCalled()
    expect(sidebar.props('activeSessionId')).toBe('original')
    composer.vm.$emit('stop')
    await flushPromises()
    wrapper.unmount()
  })

  it('blocks sending into a deleting session without clearing its draft', async () => {
    let finishDelete
    cognitionApi.deleteChatSession.mockReturnValueOnce(
      new Promise((resolve) => {
        finishDelete = resolve
      })
    )
    ElMessageBox.confirm.mockResolvedValueOnce('confirm')
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    sidebar.vm.$emit('select', 'deleting-session')
    await flushPromises()
    sidebar.vm.$emit('delete', 'deleting-session')
    await flushPromises()
    composer.vm.$emit('update:modelValue', '保留待发送问题')
    composer.vm.$emit('send')
    sidebar.vm.$emit('select', 'deleting-session')
    sidebar.vm.$emit('delete', 'deleting-session')
    await flushPromises()
    expect(cognitionApi.streamChatMessage).not.toHaveBeenCalled()
    expect(cognitionApi.deleteChatSession).toHaveBeenCalledTimes(1)
    expect(cognitionApi.getChatSessionMessages).toHaveBeenCalledTimes(1)
    expect(composer.props('modelValue')).toBe('保留待发送问题')
    sidebar.vm.$emit('create')
    finishDelete({ deleted: true })
    await flushPromises()
    expect(sidebar.props('activeSessionId')).toBe('')
    wrapper.unmount()
  })

  it.each(['rejected', 'not-deleted'])(
    'retains the conversation and releases deletion after %s',
    async (outcome) => {
      ElMessageBox.confirm.mockResolvedValueOnce('confirm')
      if (outcome === 'rejected')
        cognitionApi.deleteChatSession.mockRejectedValueOnce(new Error('delete unavailable'))
      else
        cognitionApi.deleteChatSession.mockResolvedValueOnce({
          deleted: false,
          sessionId: 'retained-session'
        })
      const wrapper = await mountPanel()
      const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
      const composer = wrapper.findComponent({ name: 'ChatComposer' })
      sidebar.vm.$emit('select', 'retained-session')
      await flushPromises()
      composer.vm.$emit('update:modelValue', '保留的问题')
      sidebar.vm.$emit('delete', 'retained-session')
      await flushPromises()
      expect(sidebar.props('activeSessionId')).toBe('retained-session')
      expect(composer.props('modelValue')).toBe('保留的问题')
      composer.vm.$emit('send')
      await flushPromises()
      expect(cognitionApi.streamChatMessage).toHaveBeenCalledWith(
        expect.objectContaining({ sessionId: 'retained-session', message: '保留的问题' }),
        expect.any(Object)
      )
      wrapper.unmount()
    }
  )

  it('keeps failed history distinct from empty history and allows retry recovery', async () => {
    cognitionApi.getChatSessionMessages.mockRejectedValueOnce(new Error('history unavailable'))
    const wrapper = await mountPanel()
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    sidebar.vm.$emit('select', 'history-session')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').text()).toContain('不能视为空会话')
    expect(wrapper.findComponent({ name: 'ChatMessageList' }).exists()).toBe(false)
    composer.vm.$emit('update:modelValue', '待发送问题')
    composer.vm.$emit('send')
    await flushPromises()
    expect(cognitionApi.streamChatMessage).not.toHaveBeenCalled()
    expect(composer.props('modelValue')).toBe('待发送问题')
    await wrapper.find('[role="alert"] button').trigger('click')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(wrapper.findComponent({ name: 'ChatMessageList' }).exists()).toBe(true)
    expect(cognitionApi.getChatSessionMessages).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('reports session loading failure through the page-state event', async () => {
    const failure = new Error('session service unavailable')
    cognitionApi.listChatSessions.mockRejectedValueOnce(failure)
    const wrapper = await mountPanel()

    expect(wrapper.emitted('data-state-change')).toEqual(
      expect.arrayContaining([
        [expect.objectContaining({ state: 'loading' })],
        [expect.objectContaining({ state: 'error', errorCode: 'copilot_sessions_unavailable' })]
      ])
    )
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

  it('refreshes persisted metadata after continuing an existing session', async () => {
    const wrapper = await mountPanel()
    const sessionList = wrapper.findComponent({ name: 'ChatSessionList' })
    await sessionList.vm.$emit('select', 'session-abc12345-long')
    await flushPromises()
    cognitionApi.listChatSessions.mockResolvedValueOnce([
      {
        sessionId: 'session-abc12345-long',
        symbol: 'BTC-USDT',
        messageCount: 4,
        updatedAt: '2026-06-18T00:02:00Z'
      }
    ])
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    await composer.vm.$emit('update:modelValue', '继续只读调查')
    await composer.vm.$emit('send')
    await flushPromises()
    expect(cognitionApi.listChatSessions).toHaveBeenCalledTimes(2)
    expect(sessionList.props('sessions')[0]).toMatchObject({
      messageCount: 4,
      updatedAt: '2026-06-18T00:02:00Z'
    })
    expect(cognitionApi.streamChatMessage).toHaveBeenCalledTimes(1)
  })

  it('preserves unknown qualification in feedback telemetry', async () => {
    const wrapper = await mountPanel()
    await wrapper.findComponent({ name: 'ChatMessageList' }).vm.$emit('feedback', {
      message: { sender: 'agent', messageId: 'legacy', sessionId: 'old' },
      feedback: 'HELPFUL',
      grounded: null,
      evidenceCount: null
    })
    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith(
      expect.objectContaining({
        eventType: 'agent_chat_feedback',
        extra: expect.objectContaining({ grounded: null, evidenceCount: null })
      })
    )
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
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    expect(composer.props('modelValue')).toBe('请继续复核追因证据')
    expect(cognitionApi.streamChatMessage).not.toHaveBeenCalled()
    expect(cognitionApi.trackKpiEvent).not.toHaveBeenCalled()
    await composer.vm.$emit('send')
    await flushPromises()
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

  it.each([[], {}, ['2026-05-01T00:00:00Z']])(
    'renders CEP dry-run evidence with matchedTimes %j without claiming deployment',
    async (matchedTimes) => {
      cognitionApi.compileCepRule.mockResolvedValue({ data: '{"ruleName":"rule-1"}' })
      cognitionApi.dryRunCepRule.mockResolvedValue({
        data: {
          status: 'NO_MATCHES',
          engine: 'DETERMINISTIC_TWO_STEP_APPROXIMATION',
          totalTriggers: 0,
          triggerFrequencyPerDay: 0,
          sampleBars: 1440,
          observedDays: 1,
          matchedTimes,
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
        matchedTimes: Array.isArray(matchedTimes) ? matchedTimes : [],
        sampleBars: 1440,
        observedDays: 1
      })
    }
  )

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

  it('retains the acknowledged session after stopping without resending the investigation', async () => {
    cognitionApi.streamChatMessage.mockImplementationOnce((_payload, { signal, onEvent }) => {
      onEvent('session', { sequence: 1, payload: { sessionId: 'persisted-session' } })
      return new Promise((_resolve, reject) => {
        signal.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError')))
      })
    })
    const wrapper = await mountPanel()
    const composer = wrapper.findComponent({ name: 'ChatComposer' })
    const sidebar = wrapper.findComponent({ name: 'ChatSessionList' })
    composer.vm.$emit('update:modelValue', '读取已有证据')
    composer.vm.$emit('send')
    await nextTick()
    expect(sidebar.props('activeSessionId')).toBe('persisted-session')
    composer.vm.$emit('stop')
    await flushPromises()
    expect(sidebar.props('activeSessionId')).toBe('persisted-session')
    expect(cognitionApi.listChatSessions).toHaveBeenCalledTimes(2)
    expect(cognitionApi.sendChatMessage).not.toHaveBeenCalled()
    expect(cognitionApi.trackKpiEvent).not.toHaveBeenCalled()
    sidebar.vm.$emit('select', 'persisted-session')
    await flushPromises()
    expect(cognitionApi.getChatSessionMessages).toHaveBeenCalledWith('persisted-session')
    expect(cognitionApi.streamChatMessage).toHaveBeenCalledTimes(1)
    wrapper.unmount()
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
    expect(messageList.props('loadingStage')).toBe('正在连接研判服务…')
    expect(messageList.props('loadingElapsed')).toBe(0)
  })
})
