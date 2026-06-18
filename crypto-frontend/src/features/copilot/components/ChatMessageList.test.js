import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatMessageList from './ChatMessageList.vue'

const quickCommands = [
  {
    label: '深度行情诊断',
    command: '帮我深度诊断一下当前的K线走势和量化预测数据',
    icon: 'Aim'
  },
  {
    label: '反事实回放',
    command: '/replay 0xbc3a67d6db6c382f',
    icon: 'Histogram'
  }
]

const messages = [
  {
    messageId: 'user-1',
    sender: 'user',
    content: '看一下 BTC',
    createdAt: '2026-06-18T01:00:00Z'
  },
  {
    messageId: 'agent-1',
    sender: 'agent',
    content: '### 诊断结论',
    createdAt: '2026-06-18T01:00:03Z'
  }
]

const mountList = (props = {}) =>
  shallowMount(ChatMessageList, {
    props: {
      messages: [],
      loading: false,
      loadingStage: '正在理解你的问题…',
      loadingElapsed: 0,
      symbol: 'BTC-USDT',
      quickCommands,
      ...props
    },
    global: {
      stubs: {
        ChatWelcomePanel: {
          name: 'ChatWelcomePanel',
          props: ['quickCommands'],
          emits: ['apply-command'],
          template: '<section class="welcome-stub" />'
        },
        ChatMessageBubble: {
          name: 'ChatMessageBubble',
          props: ['message', 'symbol'],
          template: '<article class="message-bubble-stub">{{ message.content }}</article>'
        },
        ChatLoadingBubble: {
          name: 'ChatLoadingBubble',
          props: ['stage', 'elapsed'],
          template: '<section class="loading-bubble-stub">{{ stage }} {{ elapsed }}s</section>'
        }
      }
    }
  })

describe('ChatMessageList', () => {
  it('renders the welcome panel for an empty conversation and forwards quick commands', async () => {
    const wrapper = mountList()

    const welcome = wrapper.findComponent({ name: 'ChatWelcomePanel' })
    expect(welcome.exists()).toBe(true)
    expect(welcome.props('quickCommands')).toEqual(quickCommands)

    await welcome.vm.$emit('apply-command', '/replay 0xbc3a67d6db6c382f')

    expect(wrapper.emitted('apply-command')[0]).toEqual(['/replay 0xbc3a67d6db6c382f'])
  })

  it('renders one message bubble per message and passes the active symbol', () => {
    const wrapper = mountList({ messages })

    expect(wrapper.findComponent({ name: 'ChatWelcomePanel' }).exists()).toBe(false)
    const bubbles = wrapper.findAllComponents({ name: 'ChatMessageBubble' })
    expect(bubbles).toHaveLength(2)
    expect(bubbles[0].props('message')).toEqual(messages[0])
    expect(bubbles[1].props('message')).toEqual(messages[1])
    expect(bubbles[1].props('symbol')).toBe('BTC-USDT')
  })

  it('renders the active loading bubble with stage and elapsed seconds', () => {
    const wrapper = mountList({
      loading: true,
      loadingStage: '正在多步推理与交叉验证…',
      loadingElapsed: 7
    })

    const loadingBubble = wrapper.findComponent({ name: 'ChatLoadingBubble' })
    expect(loadingBubble.exists()).toBe(true)
    expect(loadingBubble.props('stage')).toBe('正在多步推理与交叉验证…')
    expect(loadingBubble.props('elapsed')).toBe(7)
  })

  it('exposes a scrollToBottom method for the parent chat flow', () => {
    const wrapper = mountList()

    expect(wrapper.find('.chat-messages-area').exists()).toBe(true)
    expect(typeof wrapper.vm.scrollToBottom).toBe('function')
    expect(() => wrapper.vm.scrollToBottom()).not.toThrow()
  })
})
