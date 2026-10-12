import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatMessageBubble from './ChatMessageBubble.vue'

it('distinguishes a truncated stream from missing evidence', () => {
  const wrapper = mountBubble({ message: { ...agentMessage, truncated: true, viewSpec: null } })
  expect(wrapper.get('[role="status"]').text()).toContain('这不表示没有证据')
  expect(wrapper.findComponent({ name: 'DynamicViewRenderer' }).exists()).toBe(false)
  wrapper.unmount()
})

const agentMessage = {
  messageId: 'agent-1',
  sender: 'agent',
  content: '### 诊断结论\n\n**风险** 可控',
  createdAt: '2026-06-18T01:02:03',
  steps: [
    {
      stepNumber: 1,
      durationMs: 12,
      thought: '读取行情',
      action: 'query_market',
      observation: '{"price":100}'
    },
    { stepNumber: 2, durationMs: 8, thought: '形成结论', action: 'final_answer', observation: 'ok' }
  ],
  isTemplateFallback: true,
  fallbackReason: 'template_low_confidence',
  grounded: true,
  evidenceCount: 1,
  dataMissingReason: null,
  viewSpec: JSON.stringify({
    type: 'ORDERBOOK_SNAPSHOT',
    title: '盘口快照',
    data: { bids: [[100, 1]], asks: [[101, 2]] }
  })
}

const mountBubble = (props = {}) =>
  shallowMount(ChatMessageBubble, {
    props: {
      message: agentMessage,
      symbol: 'BTC-USDT',
      ...props
    },
    global: {
      stubs: {
        'el-icon': { template: '<i><slot /></i>' },
        Cpu: { template: '<span />' },
        User: { template: '<span />' },
        ChatStepTimeline: {
          name: 'ChatStepTimeline',
          props: [
            'steps',
            'isTemplateFallback',
            'fallbackReason',
            'grounded',
            'evidenceCount',
            'dataMissingReason'
          ],
          template: '<section class="timeline-stub">{{ steps.length }} steps</section>'
        },
        DynamicViewRenderer: {
          name: 'DynamicViewRenderer',
          props: ['type', 'title', 'symbol', 'data'],
          template:
            '<section class="dynamic-view-stub">{{ type }} {{ title }} {{ symbol }}</section>'
        }
      }
    }
  })

describe('ChatMessageBubble', () => {
  it('renders an agent message with timeline, markdown, dynamic view and time', () => {
    const wrapper = mountBubble()

    expect(wrapper.classes()).toContain('is-agent')
    expect(wrapper.attributes('role')).toBe('article')
    expect(wrapper.attributes('aria-label')).toBe('研判回答')
    expect(wrapper.find('.message-content').text()).toContain('诊断结论')
    expect(wrapper.find('.message-content').html()).toContain('<strong>风险</strong>')
    expect(wrapper.find('.message-time').text()).toBe('01:02:03')

    const timeline = wrapper.findComponent({ name: 'ChatStepTimeline' })
    expect(timeline.props('steps')).toEqual(agentMessage.steps)
    expect(timeline.props('isTemplateFallback')).toBe(true)
    expect(timeline.props('fallbackReason')).toBe('template_low_confidence')
    expect(timeline.props('grounded')).toBe(true)
    expect(timeline.props('evidenceCount')).toBe(1)
    expect(timeline.props('dataMissingReason')).toBeNull()

    const dynamicView = wrapper.findComponent({ name: 'DynamicViewRenderer' })
    expect(dynamicView.props('type')).toBe('ORDERBOOK_SNAPSHOT')
    expect(dynamicView.props('title')).toBe('盘口快照')
    expect(dynamicView.props('symbol')).toBe('BTC-USDT')
    expect(dynamicView.props('data')).toEqual({ bids: [[100, 1]], asks: [[101, 2]] })
    expect(wrapper.text()).toContain('有用')
    expect(wrapper.text()).toContain('误导')
    expect(wrapper.text()).toContain('采纳参考')
    expect(wrapper.text()).toContain('忽略')
  })

  it('emits explicit feedback for agent messages', async () => {
    const wrapper = mountBubble()

    const buttons = wrapper.findAll('button.feedback-action')
    expect(buttons).toHaveLength(4)

    await buttons[0].trigger('click')
    await buttons[1].trigger('click')
    await buttons[2].trigger('click')
    await buttons[3].trigger('click')

    expect(wrapper.emitted('feedback')).toEqual([
      [
        {
          message: agentMessage,
          feedback: 'HELPFUL',
          grounded: true,
          evidenceCount: 1,
          dataMissingReason: null
        }
      ],
      [
        {
          message: agentMessage,
          feedback: 'MISLEADING',
          grounded: true,
          evidenceCount: 1,
          dataMissingReason: null
        }
      ],
      [
        {
          message: agentMessage,
          feedback: 'ADOPTED',
          grounded: true,
          evidenceCount: 1,
          dataMissingReason: null
        }
      ],
      [
        {
          message: agentMessage,
          feedback: 'IGNORED',
          grounded: true,
          evidenceCount: 1,
          dataMissingReason: null
        }
      ]
    ])
  })

  it('does not crash when an agent message has malformed steps', () => {
    expect(() => mountBubble({ message: { ...agentMessage, steps: {} } })).not.toThrow()
  })

  it('preserves unknown evidence qualification despite a successful tool observation', async () => {
    const wrapper = mountBubble({
      message: {
        ...agentMessage,
        grounded: undefined,
        evidenceCount: undefined,
        steps: [
          {
            stepNumber: 1,
            action: 'query_orderbook_snapshot',
            observation: '{"provenance":"OBSERVED","bids":[[100,1]],"asks":[[101,1]]}'
          }
        ]
      }
    })

    const timeline = wrapper.findComponent({ name: 'ChatStepTimeline' })
    expect(timeline.props('grounded')).toBeNull()
    expect(timeline.props('evidenceCount')).toBeNull()
    await wrapper.find('.feedback-action').trigger('click')
    expect(wrapper.emitted('feedback')[0][0]).toMatchObject({
      grounded: null,
      evidenceCount: null
    })
  })

  it('renders a user message without agent-only views', () => {
    const wrapper = mountBubble({
      message: {
        messageId: 'user-1',
        sender: 'user',
        content: '看一下 BTC',
        createdAt: '2026-06-18T01:03:04',
        viewSpec: '{}',
        steps: []
      }
    })

    expect(wrapper.classes()).toContain('is-user')
    expect(wrapper.find('.message-content').text()).toContain('看一下 BTC')
    expect(wrapper.findComponent({ name: 'ChatStepTimeline' }).exists()).toBe(false)
    expect(wrapper.findComponent({ name: 'DynamicViewRenderer' }).exists()).toBe(false)
    expect(wrapper.find('.feedback-actions').exists()).toBe(false)
    expect(wrapper.find('.message-time').text()).toBe('01:03:04')
  })
})
