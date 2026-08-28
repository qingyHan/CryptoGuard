import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatStepTimeline from './ChatStepTimeline.vue'

const Passthrough = {
  template: '<div><slot name="title" /><slot /></div>'
}

const steps = [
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
]

const mountTimeline = (props = {}) =>
  shallowMount(ChatStepTimeline, {
    props: {
      steps,
      ...props
    },
    global: {
      stubs: {
        'el-collapse': Passthrough,
        'el-collapse-item': Passthrough,
        'el-scrollbar': Passthrough
      }
    }
  })

describe('ChatStepTimeline', () => {
  it('renders evidence counts, fallback marker and step details', () => {
    const wrapper = mountTimeline({
      grounded: true,
      evidenceCount: 1,
      isTemplateFallback: true,
      fallbackReason: 'template_low_confidence'
    })

    expect(wrapper.text()).toContain('2 steps')
    expect(wrapper.text()).toContain('1 tools')
    expect(wrapper.text()).toContain('项目证据 1 项')
    expect(wrapper.text()).toContain('fallback: template_low_confidence')
    expect(wrapper.text()).toContain('展开调查工作流证据链 (共 2 步)')
    expect(wrapper.text()).toContain('第 1 步推理 (耗时: 12ms)')
    expect(wrapper.text()).toContain('读取行情')
    expect(wrapper.text()).toContain('query_market({"symbol":"BTC-USDT"})')
    expect(wrapper.find('.observation-pre').text()).toContain('"price": 100')
  })

  it('omits the timeline when there are no steps', () => {
    const wrapper = mountTimeline({ steps: [] })

    expect(wrapper.find('.investigation-accordion-container').exists()).toBe(false)
  })

  it('shows an explicit missing evidence marker for ungrounded fallback answers', () => {
    const wrapper = mountTimeline({
      isTemplateFallback: true,
      fallbackReason: 'missing_project_tool_call',
      grounded: false,
      evidenceCount: 0,
      dataMissingReason: 'missing_project_tool_call'
    })

    expect(wrapper.text()).toContain('项目证据不足')
    expect(wrapper.text()).toContain('missing_project_tool_call')
  })
})
